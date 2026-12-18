package com.example.viewmodel

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ads.AdPlaybackState
import com.example.ads.TapsellAdsManager
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result
import com.example.model.AdSquare
import com.example.model.DailyCycle
import com.example.model.SquareStatus
import com.example.model.User
import com.example.ui.components.toPersianDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val prefs = PreferencesManager(application)
    val database = AppDatabase.getInstance(application)
    val backendRepository = BackendRepository(application, database, prefs)
    val tapsellAdsManager = TapsellAdsManager(application, prefs)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _authUiState = MutableStateFlow(AuthUiState())
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    private var countdownJob: Job? = null
    private var otpTimerJob: Job? = null

    var isTickerEnabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                countdownJob?.cancel()
            } else if (countdownJob?.isActive != true) {
                startCycleCountdownTicker()
            }
        }

    init {
        val initialCachedLogin = backendRepository.parseCachedLoginNotification()
        if (initialCachedLogin != null) {
            _uiState.update { it.copy(loginNotification = initialCachedLogin) }
        }
        checkSavedSession()
        observeTapsellAdState()
        startCycleCountdownTicker()
        fetchLoginNotification()
    }

    private fun fetchLoginNotification() {
        viewModelScope.launch {
            val res = backendRepository.fetchLoginNotificationConfig()
            if (res is Result.Success) {
                _uiState.update { it.copy(loginNotification = res.data) }
            }
        }
    }

    private fun checkSavedSession() {
        val cachedLogin = backendRepository.parseCachedLoginNotification()
        if (!prefs.isLoggedIn || prefs.userId.isEmpty() || prefs.firstName == "کاربر" || prefs.phoneNumber == "09120000000") {
            // First time entry: clear dummy session and present AuthScreen so user enters their real details
            prefs.clearSession()
            _uiState.update {
                it.copy(
                    currentUser = null,
                    currentScreen = AppScreen.AUTH,
                    loginNotification = cachedLogin ?: it.loginNotification
                )
            }
            return
        }

        val user = User(
            id = prefs.userId,
            firstName = prefs.firstName,
            lastName = prefs.lastName,
            phoneNumber = prefs.phoneNumber,
            totalScore = prefs.totalScore,
            token = prefs.authToken,
            notificationsEnabled = prefs.notificationsEnabled
        )
        val cachedAnn = backendRepository.parseCachedAnnouncement()
        val cachedBanners = backendRepository.parseCachedAdBanners()
        _uiState.update {
            it.copy(
                currentUser = user,
                activeAnnouncement = cachedAnn,
                promoAdBanners = cachedBanners,
                promoAdBannersClockOffsetMs = prefs.cachedAdBannersClockOffsetMs,
                currentScreen = AppScreen.HOME,
                isTestAdsEnabled = prefs.useTestAds
            )
        }
        com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
        preloadCachedHistories(user.id)
        viewModelScope.launch {
            val res = backendRepository.fetchLoginNotificationConfig()
            if (res is Result.Success) {
                _uiState.update { it.copy(loginNotification = res.data) }
            }
        }
        refreshData()
    }

    private fun preloadCachedHistories(userId: String) {
        if (userId.isBlank()) return
        viewModelScope.launch {
            val cachedClaims = backendRepository.getCachedClaimsHistory(userId)
            _uiState.update { state ->
                state.copy(
                    userClaimsHistory = if (state.userClaimsHistory.isEmpty() && cachedClaims.isNotEmpty()) cachedClaims else state.userClaimsHistory
                )
            }
        }
    }

    private fun observeTapsellAdState() {
        viewModelScope.launch {
            tapsellAdsManager.adState.collect { adState ->
                when (adState) {
                    is AdPlaybackState.Loading -> {
                        // Mark square in UI as LOADING
                        updateSquareStatus(adState.squareNumber, SquareStatus.LOADING)
                    }
                    is AdPlaybackState.Playing -> {
                        updateSquareStatus(adState.squareNumber, SquareStatus.PLAYING)
                        _uiState.update {
                            it.copy(
                                activePlayingSquare = adState.squareNumber
                            )
                        }
                    }
                    is AdPlaybackState.Completed -> {
                        // Handled when Tapsell grants reward
                    }
                    is AdPlaybackState.Error -> {
                        updateSquareStatus(adState.squareNumber, SquareStatus.FAILED)
                        _uiState.update {
                            it.copy(
                                errorMessage = adState.message,
                                activePlayingSquare = null
                            )
                        }
                    }
                    is AdPlaybackState.Idle -> {
                        // Idle
                    }
                }
            }
        }
    }

    fun navigateTo(screen: AppScreen) {
        _uiState.update { it.copy(currentScreen = screen, errorMessage = null, infoMessage = null) }
        if (screen == AppScreen.PRIZES) {
            loadRewardsData()
        } else if (screen == AppScreen.LEADERBOARD) {
            loadLeaderboard()
        } else if (screen == AppScreen.MEMBERSHIP) {
            loadMembershipData()
        } else if (screen == AppScreen.SQUARES || screen == AppScreen.HOME) {
            refreshData()
        }
    }

    fun refreshData() {
        val user = _uiState.value.currentUser ?: return
        refreshAdBanners(force = true)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val cycle = backendRepository.ensureActiveCycle(user.id)
            val squares = backendRepository.getSquares(user.id)
            val prizes = backendRepository.getPrizes()

            // Fetch active competition info & sync user score
            val compResult = backendRepository.getCurrentCompetition(user.id)
            var activeComp: com.example.model.CompetitionInfo? = null
            var updatedUser = user
            if (compResult is Result.Success) {
                val (comp, serverScore) = compResult.data
                activeComp = comp
                if (serverScore != user.totalScore) {
                    updatedUser = user.copy(totalScore = serverScore)
                    prefs.totalScore = serverScore
                    database.userDao().updateScore(user.id, serverScore)
                }
            }

            // Fetch active announcement from server (with offline cached fallback)
            val annResult = backendRepository.getActiveAnnouncement()
            val activeAnn = if (annResult is Result.Success) annResult.data else _uiState.value.activeAnnouncement

            // Fetch login notification config
            val loginNotifResult = backendRepository.fetchLoginNotificationConfig()
            val loginNotif = if (loginNotifResult is Result.Success) loginNotifResult.data else _uiState.value.loginNotification

            _uiState.update {
                it.copy(
                    dailyCycle = cycle,
                    squares = squares,
                    prizes = prizes,
                    activeCompetition = activeComp ?: it.activeCompetition,
                    activeAnnouncement = activeAnn,
                    loginNotification = loginNotif,
                    currentUser = updatedUser,
                    isLoading = false
                )
            }
            launch(Dispatchers.IO) {
                tapsellAdsManager.initializeSdk()
            }
            if (_uiState.value.leaderboard.isEmpty()) {
                launch {
                    val lbResult = backendRepository.fetchLeaderboard(user.id)
                    if (lbResult is Result.Success) {
                        _uiState.update { it.copy(leaderboard = lbResult.data) }
                    }
                }
            }
            checkAndShowFeedbackDialog()
        }
    }

    fun loadLeaderboard() {
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLeaderboardLoading = true,
                    leaderboardErrorMessage = null,
                    leaderboardErrorCode = null
                )
            }
            when (val result = backendRepository.fetchLeaderboard(user.id)) {
                is Result.Success -> {
                    _uiState.update {
                        it.copy(
                            leaderboard = result.data,
                            isLeaderboardLoading = false,
                            leaderboardErrorMessage = null,
                            leaderboardErrorCode = null
                        )
                    }
                }
                is Result.Error -> {
                    _uiState.update {
                        it.copy(
                            isLeaderboardLoading = false,
                            leaderboardErrorMessage = result.message,
                            leaderboardErrorCode = if (result.code != -1) result.code else null
                        )
                    }
                }
            }
        }
    }

    fun loadRewardsData(categorySlug: String? = null) {
        viewModelScope.launch {
            val user = _uiState.value.currentUser
            val cachedClaims = if (user != null && user.id.isNotBlank()) {
                backendRepository.getCachedClaimsHistory(user.id)
            } else {
                emptyList()
            }

            _uiState.update {
                it.copy(
                    isRewardsLoading = true,
                    rewardsErrorMessage = null,
                    selectedCategorySlug = categorySlug,
                    userClaimsHistory = if (it.userClaimsHistory.isEmpty() && cachedClaims.isNotEmpty()) cachedClaims else it.userClaimsHistory
                )
            }

            // 1. Fetch Categories
            val catRes = backendRepository.fetchRewardCategories()
            val categories = if (catRes is Result.Success) catRes.data else emptyList()

            // 2. Fetch Appearance (live from server)
            val appRes = backendRepository.fetchRewardAppearance()
            val appearance = if (appRes is Result.Success) appRes.data else _uiState.value.rewardAppearance

            // 3. Fetch Rewards List
            val rewardsRes = backendRepository.fetchRewards(categorySlug = categorySlug)

            // 4. Fetch User Claims History (server-authoritative when online; fallback to Room cache when offline)
            var claimsHistory = cachedClaims
            var isClaimsOffline = false
            if (user != null && user.id.isNotBlank()) {
                val claimsRes = backendRepository.fetchUserClaimsHistory(user.id)
                if (claimsRes is Result.Success) {
                    claimsHistory = claimsRes.data
                    isClaimsOffline = false
                } else {
                    claimsHistory = cachedClaims
                    isClaimsOffline = cachedClaims.isNotEmpty()
                }
            }

            val appearanceErr = (appRes as? Result.Error)?.message
            if (rewardsRes is Result.Success) {
                _uiState.update {
                    it.copy(
                        rewardCategories = categories,
                        rewardAppearance = appearance,
                        rewardItems = rewardsRes.data,
                        userClaimsHistory = claimsHistory,
                        isClaimsHistoryOffline = isClaimsOffline,
                        isRewardsLoading = false,
                        rewardsErrorMessage = appearanceErr
                    )
                }
            } else {
                val err = appearanceErr
                    ?: (rewardsRes as? Result.Error)?.message
                    ?: "خطا در دریافت اطلاعات جایزه از سرور"
                _uiState.update {
                    it.copy(
                        rewardCategories = categories,
                        rewardAppearance = appearance,
                        userClaimsHistory = claimsHistory,
                        isClaimsHistoryOffline = isClaimsOffline,
                        isRewardsLoading = false,
                        rewardsErrorMessage = err
                    )
                }
            }
        }
    }

    fun submitRewardClaim(
        rewardId: String,
        recipientName: String,
        phone: String,
        address: String,
        onSuccess: () -> Unit
    ) {
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(claimingRewardId = rewardId, rewardsErrorMessage = null) }
            when (val result = backendRepository.submitRewardClaim(rewardId, recipientName, phone, address)) {
                is Result.Success -> {
                    _uiState.update {
                        it.copy(
                            claimingRewardId = null,
                            claimSuccessMessage = "درخواست شما با کد پیگیری ${result.data.trackingCode} ثبت شد."
                        )
                    }
                    loadRewardsData(_uiState.value.selectedCategorySlug)
                    refreshData()
                    onSuccess()
                }
                is Result.Error -> {
                    _uiState.update {
                        it.copy(
                            claimingRewardId = null,
                            rewardsErrorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun updateGiftBanner(
        title: String,
        description: String,
        imageUrl: String,
        isActive: Boolean,
        termsText: String = "",
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isRewardsLoading = true, rewardsErrorMessage = null, claimSuccessMessage = null) }
            when (val res = backendRepository.updateRewardAppearance(title, description, imageUrl, isActive, termsText)) {
                is Result.Success -> {
                    _uiState.update {
                        it.copy(
                            rewardAppearance = res.data,
                            isRewardsLoading = false,
                            claimSuccessMessage = "تغییرات بنر هدیه با موفقیت در سرور و دیتابیس ذخیره شد."
                        )
                    }
                    loadRewardsData()
                    onSuccess()
                }
                is Result.Error -> {
                    _uiState.update {
                        it.copy(
                            isRewardsLoading = false,
                            rewardsErrorMessage = res.message
                        )
                    }
                }
            }
        }
    }

    fun clearRewardsMessages() {
        _uiState.update { it.copy(rewardsErrorMessage = null, claimSuccessMessage = null) }
    }

    /**
     * Continuous 1-second ticker to update 24-hour cycle countdown and handle auto-resets
     */
    private fun startCycleCountdownTicker() {
        if (!isTickerEnabled) return
        countdownJob?.cancel()
        countdownJob = viewModelScope.launch {
            while (isActive && isTickerEnabled) {
                delay(1000)
                val cycle = _uiState.value.dailyCycle
                if (cycle != null) {
                    if (cycle.isExpired) {
                        // Cycle expired! Auto-reset the 50 squares
                        val user = _uiState.value.currentUser
                        if (user != null) {
                            val newCycle = backendRepository.ensureActiveCycle(user.id)
                            val newSquares = backendRepository.getSquares(user.id)
                            _uiState.update {
                                it.copy(
                                    dailyCycle = newCycle,
                                    squares = newSquares,
                                    infoMessage = "دوره ۲۴ ساعته جدید آغاز شد! تمام ۱۰۰ مربع باز شدند."
                                )
                            }
                        }
                    } else {
                        // Force recomposition for live countdown display
                        _uiState.update { it.copy(dailyCycle = cycle.copy()) }
                    }
                }
            }
        }
    }

    /**
     * User clicks on a square in the 50-squares grid
     */
    fun onSquareClicked(activity: Activity, square: AdSquare) {
        if (square.status == SquareStatus.COMPLETED) {
            _uiState.update {
                it.copy(infoMessage = "این مربع در این دوره تکمیل شده و ۱ امتیاز آن دریافت شده است.")
            }
            return
        }

        if (square.status == SquareStatus.LOADING || square.status == SquareStatus.PLAYING) {
            return
        }

        val cycle = _uiState.value.dailyCycle
        if (cycle != null && cycle.isExpired) {
            refreshData()
            return
        }

        // Request Rewarded Video Ad via Tapsell Ads Manager
        tapsellAdsManager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = square.squareNumber,
            scope = viewModelScope,
            onReadyToShow = {
                // Video ad opened natively by Tapsell Plus SDK
            },
            onRewarded = { nonce ->
                onAdWatchedCompletely(square.squareNumber, 15)
            },
            onError = { error ->
                updateSquareStatus(square.squareNumber, SquareStatus.FAILED)
                _uiState.update { it.copy(errorMessage = error, activePlayingSquare = null) }
            }
        )
    }

    private fun updateSquareStatus(squareNumber: Int, status: SquareStatus) {
        viewModelScope.launch {
            backendRepository.updateSquareStatus(squareNumber, status)
            _uiState.update { state ->
                val updated = state.squares.map { sq ->
                    if (sq.squareNumber == squareNumber) sq.copy(status = status) else sq
                }
                state.copy(squares = updated)
            }
        }
    }

    /**
     * Called when the rewarded video player finishes completely.
     * Submits the completion proof to the backend repository.
     */
    fun onAdWatchedCompletely(squareNumber: Int, durationSeconds: Int) {
        val user = _uiState.value.currentUser ?: return

        tapsellAdsManager.notifyAdCompleted(squareNumber, durationSeconds) { rewardNonce ->
            viewModelScope.launch {
                _uiState.update { it.copy(isLoading = true) }

                when (val result = backendRepository.completeAdAndAwardPoint(
                    userId = user.id,
                    squareNumber = squareNumber,
                    rewardNonce = rewardNonce,
                    adDurationSeconds = durationSeconds
                )) {
                    is Result.Success -> {
                        val newScore = result.data
                        val updatedUser = user.copy(totalScore = newScore)
                        val squares = backendRepository.getSquares(user.id)
                        val cycle = backendRepository.ensureActiveCycle(user.id)
                        val diff = (newScore - user.totalScore).coerceAtLeast(user.multiplier.coerceAtLeast(1))

                        _uiState.update {
                            it.copy(
                                currentUser = updatedUser,
                                squares = squares,
                                dailyCycle = cycle,
                                isLoading = false,
                                activePlayingSquare = null,
                                awardedPointsModal = diff,
                                infoMessage = "تبریک! $diff امتیاز به مجموع امتیازهای شما افزوده شد."
                            )
                        }
                        loadLeaderboard()
                        tapsellAdsManager.resetState()
                    }
                    is Result.Error -> {
                        updateSquareStatus(squareNumber, SquareStatus.FAILED)
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                activePlayingSquare = null,
                                errorMessage = result.message
                            )
                        }
                        tapsellAdsManager.resetState()
                    }
                }
            }
        }
    }

    /**
     * User closed ad before completion
     */
    fun onAdDismissedEarly(squareNumber: Int) {
        tapsellAdsManager.notifyAdDismissedPrematurely(squareNumber)
        updateSquareStatus(squareNumber, SquareStatus.READY)
        _uiState.update {
            it.copy(
                activePlayingSquare = null,
                errorMessage = "ویدیو تا انتها مشاهده نشد. طبق قوانین تپسل، برای ثبت امتیاز باید ویدیو کامل دیده شود."
            )
        }
        tapsellAdsManager.resetState()
    }

    fun dismissRewardModal() {
        _uiState.update { it.copy(awardedPointsModal = null) }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    // --- Authentication ---

    private fun isAllowedPersianNameChar(ch: Char): Boolean {
        return ch in '\u0621'..'\u064A' ||
            ch == '\u067E' || // پ
            ch == '\u0686' || // چ
            ch == '\u0698' || // ژ
            ch == '\u06A9' || // ک
            ch == '\u06AF' || // گ
            ch == '\u06CC' || // ی
            ch == '\u0622' || // آ
            ch == '\u0623' || // أ
            ch == '\u0624' || // ؤ
            ch == '\u0625' || // إ
            ch == '\u0626' || // ئ
            ch == '\u06C0' || // ۀ
            ch == '\u200C' || // نیم‌فاصله
            ch == ' '
    }

    private fun sanitizePersianName(input: String): Pair<String, Boolean> {
        val filtered = input.filter { isAllowedPersianNameChar(it) }
        return filtered to (filtered.length != input.length)
    }

    private fun isValidPersianName(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        val hasPersianLetter = trimmed.any { it != ' ' && it != '\u200C' && isAllowedPersianNameChar(it) }
        return hasPersianLetter && trimmed.all { isAllowedPersianNameChar(it) }
    }

    private fun normalizePhoneDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '0'..'9' -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun onFirstNameChange(value: String) {
        val (filtered, hadInvalidChars) = sanitizePersianName(value)
        _authUiState.update {
            it.copy(
                firstName = filtered,
                errorMessage = if (hadInvalidChars) "نام باید فقط با حروف فارسی وارد شود." else null
            )
        }
    }

    fun onLastNameChange(value: String) {
        val (filtered, hadInvalidChars) = sanitizePersianName(value)
        _authUiState.update {
            it.copy(
                lastName = filtered,
                errorMessage = if (hadInvalidChars) "نام خانوادگی باید فقط با حروف فارسی وارد شود." else null
            )
        }
    }

    fun onPhoneNumberChange(value: String) {
        val digitsOnly = normalizePhoneDigits(value).take(11)
        val phoneErr = if (digitsOnly.isNotEmpty() && !digitsOnly.startsWith("0")) {
            "شماره موبایل حتماً باید با عدد 0 شروع شود."
        } else null
        _authUiState.update { it.copy(phoneNumber = digitsOnly, errorMessage = phoneErr) }
    }

    fun onPasswordChange(value: String) = _authUiState.update { it.copy(password = value, errorMessage = null) }
    fun onAuthModeChange(mode: AuthMode) = _authUiState.update { it.copy(authMode = mode, errorMessage = null, infoMessage = null) }
    fun onOtpCodeChange(value: String) = _authUiState.update { it.copy(otpCode = value, errorMessage = null) }

    private fun validateAuthInputs(state: AuthUiState): String? {
        val first = state.firstName.trim()
        val last = state.lastName.trim()
        val phone = normalizePhoneDigits(state.phoneNumber.trim())

        if (first.isEmpty()) return "لطفاً نام خود را با حروف فارسی وارد کنید."
        if (!isValidPersianName(first)) return "نام باید فقط شامل حروف فارسی باشد."
        if (last.isEmpty()) return "لطفاً نام خانوادگی خود را با حروف فارسی وارد کنید."
        if (!isValidPersianName(last)) return "نام خانوادگی باید فقط شامل حروف فارسی باشد."
        if (phone.isEmpty()) return "لطفاً شماره موبایل ۱۱ رقمی خود را وارد کنید."
        if (!phone.startsWith("0")) return "شماره موبایل حتماً باید با عدد 0 شروع شود."
        if (phone.length != 11) return "شماره موبایل باید دقیقاً ۱۱ رقم باشد."
        if (!phone.matches(Regex("^09[0-9]{9}\$"))) return "شماره موبایل معتبر نیست؛ باید ۱۱ رقم بوده و با 09 آغاز شود."
        return null
    }

    fun loginOrRegister() {
        val state = _authUiState.value
        val validationError = validateAuthInputs(state)
        if (validationError != null) {
            _authUiState.update { it.copy(errorMessage = validationError) }
            return
        }
        val cleanFirstName = state.firstName.trim()
        val cleanLastName = state.lastName.trim()
        val cleanPhone = normalizePhoneDigits(state.phoneNumber.trim())
        val pin = state.password.trim()

        viewModelScope.launch {
            _authUiState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val result = backendRepository.loginDirectly(
                firstName = cleanFirstName,
                lastName = cleanLastName,
                phoneNumber = cleanPhone,
                password = pin
            )) {
                is Result.Success -> {
                    val user = result.data.copy(notificationsEnabled = prefs.notificationsEnabled)
                    _authUiState.update { AuthUiState() }
                    _uiState.update {
                        it.copy(
                            currentUser = user,
                            currentScreen = AppScreen.HOME,
                            infoMessage = "خوش آمدید، ${user.firstName} عزیز!"
                        )
                    }
                    com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
                    preloadCachedHistories(user.id)
                    refreshData()
                }
                is Result.Error -> {
                    _authUiState.update { it.copy(isLoading = false, errorMessage = result.message) }
                }
            }
        }
    }

    fun requestOtp() {
        val state = _authUiState.value
        val validationError = validateAuthInputs(state)
        if (validationError != null) {
            _authUiState.update { it.copy(errorMessage = validationError) }
            return
        }

        viewModelScope.launch {
            _authUiState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val result = backendRepository.requestOtp(state.phoneNumber)) {
                is Result.Success -> {
                    val code = result.data
                    _authUiState.update {
                        it.copy(
                            isLoading = false,
                            isOtpSent = true,
                            simulatedSentOtp = code,
                            otpCountdown = 120,
                            otpCode = code // Auto-fill convenience for testability
                        )
                    }
                    startOtpTimer()
                }
                is Result.Error -> {
                    _authUiState.update { it.copy(isLoading = false, errorMessage = result.message) }
                }
            }
        }
    }

    private fun startOtpTimer() {
        otpTimerJob?.cancel()
        otpTimerJob = viewModelScope.launch {
            while (_authUiState.value.otpCountdown > 0) {
                delay(1000)
                _authUiState.update { it.copy(otpCountdown = it.otpCountdown - 1) }
            }
        }
    }

    fun verifyOtpAndSubmit() {
        val state = _authUiState.value
        if (state.otpCode.length < 4) {
            _authUiState.update { it.copy(errorMessage = "کد تایید را وارد کنید.") }
            return
        }

        viewModelScope.launch {
            _authUiState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val result = backendRepository.verifyOtpAndLogin(
                firstName = state.firstName,
                lastName = state.lastName,
                phoneNumber = state.phoneNumber,
                otpCode = state.otpCode
            )) {
                is Result.Success -> {
                    val user = result.data.copy(notificationsEnabled = prefs.notificationsEnabled)
                    _authUiState.update { AuthUiState() }
                    _uiState.update {
                        it.copy(
                            currentUser = user,
                            currentScreen = AppScreen.HOME,
                            infoMessage = "خوش آمدید، ${user.firstName} عزیز!"
                        )
                    }
                    com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
                    preloadCachedHistories(user.id)
                    refreshData()
                }
                is Result.Error -> {
                    _authUiState.update { it.copy(isLoading = false, errorMessage = result.message) }
                }
            }
        }
    }

    fun logout() {
        val currentLoginNotif = _uiState.value.loginNotification
        val cachedLogin = backendRepository.parseCachedLoginNotification()
        com.example.CompetitionReminderManager.onUserLoggedOut(getApplication())
        prefs.clearSession()
        _uiState.update {
            MainUiState(
                currentScreen = AppScreen.AUTH,
                loginNotification = cachedLogin ?: currentLoginNotif
            )
        }
        fetchLoginNotification()
    }

    fun loadMembershipData() {
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isMembershipLoading = true, errorMessage = null) }
            val panelsResult = backendRepository.getPanels()
            val membershipResult = backendRepository.getMyMembership(user.id)

            var panelsList = emptyList<org.json.JSONObject>()
            if (panelsResult is Result.Success) {
                val jsonArray = panelsResult.data
                val list = mutableListOf<org.json.JSONObject>()
                for (i in 0 until jsonArray.length()) {
                    list.add(jsonArray.getJSONObject(i))
                }
                panelsList = list
            }

            var memObj: org.json.JSONObject? = null
            if (membershipResult is Result.Success) {
                memObj = membershipResult.data
                val membership = memObj.optJSONObject("membership")
                if (membership != null) {
                    val pType = membership.optString("panelType", "free")
                    val mult = membership.optInt("multiplier", 1)
                    val updatedUser = user.copy(panelType = pType, multiplier = mult)
                    _uiState.update { it.copy(currentUser = updatedUser) }
                    prefs.saveMembershipSession(pType, mult)
                }
            }

            _uiState.update {
                it.copy(
                    panels = panelsList,
                    userMembership = memObj,
                    isMembershipLoading = false
                )
            }
        }
    }


    fun toggleNotificationPreference(enabled: Boolean) {
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            when (val result = backendRepository.updateNotificationPreference(user.id, enabled)) {
                is Result.Success -> {
                    prefs.notificationsEnabled = enabled
                    if (enabled) {
                        com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
                    } else {
                        com.example.CompetitionReminderManager.onUserLoggedOut(getApplication())
                    }
                    _uiState.update {
                        it.copy(
                            currentUser = user.copy(notificationsEnabled = enabled),
                            isLoading = false
                        )
                    }
                }
                is Result.Error -> {
                    _uiState.update { it.copy(isLoading = false, errorMessage = result.message) }
                }
            }
        }
    }

    fun toggleTestAds(enabled: Boolean) {
        prefs.useTestAds = enabled
        _uiState.update { it.copy(isTestAdsEnabled = enabled) }
    }

    fun markFeedbackShown() {
        prefs.isFeedbackShown = true
        _uiState.update { it.copy(showFeedbackDialog = false) }
    }

    fun submitInternalFeedback(rating: Int, comment: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingFeedback = true, errorMessage = null) }
            when (val result = backendRepository.submitFeedback(rating, comment)) {
                is Result.Success -> {
                    val newScore = result.data.optInt("newTotalScore", prefs.totalScore)
                    val user = _uiState.value.currentUser?.copy(totalScore = newScore)
                    prefs.totalScore = newScore
                    prefs.isFeedbackRewarded = true
                    prefs.isFeedbackShown = true
                    
                    _uiState.update {
                        it.copy(
                            currentUser = user,
                            isSubmittingFeedback = false,
                            showFeedbackDialog = false,
                            feedbackSuccessMessage = "بازخورد شما با موفقیت ثبت شد و ۲ امتیاز به حساب شما افزوده گردید.",
                            awardedPointsModal = 2
                        )
                    }
                    refreshData()
                }
                is Result.Error -> {
                    _uiState.update {
                        it.copy(
                            isSubmittingFeedback = false,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun checkAndShowFeedbackDialog() {
        if (prefs.isLoggedIn && !prefs.isFeedbackShown) {
            _uiState.update { it.copy(showFeedbackDialog = true) }
        }
    }

    // ====================================================================
    // Promotional Clickable Ad Banners
    // ====================================================================
    private val trackedBannerImpressions = mutableSetOf<String>()
    private var lastPromoBannerClickTimeMs: Long = 0L
    private var lastPromoBannerClickedId: String? = null
    private var lastAdBannersRefreshMs: Long = 0L
    private var adBannersRefreshJob: kotlinx.coroutines.Job? = null

    fun refreshAdBanners(force: Boolean = false) {
        if (_uiState.value.currentUser == null) return
        val nowMs = System.currentTimeMillis()
        if (!force && (nowMs - lastAdBannersRefreshMs) < 1_500L) return
        if (adBannersRefreshJob?.isActive == true && !force) return

        adBannersRefreshJob?.cancel()
        adBannersRefreshJob = viewModelScope.launch {
            lastAdBannersRefreshMs = System.currentTimeMillis()
            val res = backendRepository.fetchActiveAdBanners()
            if (res is Result.Success) {
                _uiState.update {
                    it.copy(
                        promoAdBanners = res.data,
                        promoAdBannersClockOffsetMs = prefs.cachedAdBannersClockOffsetMs
                    )
                }
            }
        }
    }

    fun onPromoBannerVisible(bannerId: String, placement: String? = null) {
        if (bannerId.isBlank()) return
        val trackingKey = if (placement.isNullOrBlank()) bannerId else "$bannerId:$placement"
        if (!trackedBannerImpressions.add(trackingKey)) return
        val userId = _uiState.value.currentUser?.id ?: prefs.userId
        viewModelScope.launch {
            backendRepository.recordAdBannerImpression(bannerId, userId, placement)
        }
    }

    fun onPromoBannerClick(
        banner: com.example.model.PromoAdBanner,
        placement: String? = null,
        onOpenUrl: (safeUrl: String, linkOpenMode: String) -> Unit
    ) {
        val nowMs = System.currentTimeMillis()
        if (lastPromoBannerClickedId == banner.id && (nowMs - lastPromoBannerClickTimeMs) < 800L) {
            return
        }
        val safeUrl = com.example.model.PromoBannerUrlValidator.normalizeSafeHttpUrl(banner.targetUrl)
            ?: return
        val effectiveNowMs = nowMs + _uiState.value.promoAdBannersClockOffsetMs
        if (!banner.isCurrentlyDisplayable(effectiveNowMs, placement)) return

        lastPromoBannerClickedId = banner.id
        lastPromoBannerClickTimeMs = nowMs

        val userId = _uiState.value.currentUser?.id ?: prefs.userId
        val tapNonce = java.util.UUID.randomUUID().toString()
        viewModelScope.launch {
            backendRepository.recordAdBannerClick(banner.id, userId, tapNonce, placement)
        }
        onOpenUrl(safeUrl, banner.linkOpenMode)
    }
}



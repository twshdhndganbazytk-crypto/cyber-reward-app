package com.example.viewmodel

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ads.AdPlaybackState
import com.example.ads.TapsellAdsManager
import com.example.billing.BillingResult
import com.example.billing.MyketBillingManager
import com.example.billing.PaymentMode
import com.example.billing.PaymentModeManager
import com.example.billing.PurchaseData
import com.example.receipt.PaymentReceipt
import com.example.receipt.PaymentReceiptRepository
import com.example.receipt.ReceiptStorageAndShare
import com.example.ui.components.FeedbackTone
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result
import com.example.model.AdSquare
import com.example.model.DailyCycle
import com.example.model.SquareStatus
import com.example.model.StoreProduct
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
    val billingManager = MyketBillingManager(application)
    val receiptRepository = PaymentReceiptRepository(database.paymentReceiptDao())
    val paymentModeManager = PaymentModeManager(prefs)

    private val _uiState = MutableStateFlow(
        MainUiState(activePaymentMode = paymentModeManager.activeMode)
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _authUiState = MutableStateFlow(AuthUiState())
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    private var countdownJob: Job? = null
    private var otpTimerJob: Job? = null
    private var receiptsObserverJob: Job? = null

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
        paymentModeManager.ensureProductionMode()
        viewModelScope.launch {
            receiptRepository.purgeTestReceipts()
        }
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
        val cachedAppearance = backendRepository.getCachedRewardAppearance()
        _uiState.update {
            it.copy(
                currentUser = user,
                activeAnnouncement = cachedAnn,
                promoAdBanners = cachedBanners,
                promoAdBannersClockOffsetMs = prefs.cachedAdBannersClockOffsetMs,
                rewardAppearance = cachedAppearance,
                hasCompletedFirstBatchSync = prefs.hasCompletedFirstBatchSync,
                currentScreen = AppScreen.SQUARES,
                isTestAdsEnabled = prefs.useTestAds,
                activePaymentMode = paymentModeManager.activeMode
            )
        }
        com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
        observeReceiptsForUser(user.id)
        preloadCachedHistories(user.id)
        refreshData()
    }

    private fun preloadCachedHistories(userId: String) {
        if (userId.isBlank()) return
        viewModelScope.launch {
            val cachedClaims = backendRepository.getCachedClaimsHistory(userId)
            val pendingCount = backendRepository.getPendingSyncCount(userId)
            val localSquares = recoverStaleTransientSquares(userId, backendRepository.getLocalSquares(userId))
            if (pendingCount > 0) {
                com.example.SquaresSyncScheduler.scheduleMidnightSync(getApplication())
            }
            _uiState.update { state ->
                state.copy(
                    squares = if (localSquares.isNotEmpty()) localSquares else state.squares,
                    pendingSyncCount = pendingCount,
                    hasCompletedFirstBatchSync = prefs.hasCompletedFirstBatchSync,
                    userClaimsHistory = if (state.userClaimsHistory.isEmpty() && cachedClaims.isNotEmpty()) cachedClaims else state.userClaimsHistory
                )
            }
        }
    }

    private fun recoverStaleTransientSquares(userId: String, squares: List<AdSquare>): List<AdSquare> {
        val adState = tapsellAdsManager.adState.value
        if (adState is AdPlaybackState.Loading || adState is AdPlaybackState.Playing) {
            return squares
        }
        val staleNumbers = squares
            .filter { it.status == SquareStatus.LOADING || it.status == SquareStatus.PLAYING }
            .map { it.squareNumber }
        if (staleNumbers.isEmpty()) return squares
        viewModelScope.launch {
            staleNumbers.forEach { num ->
                backendRepository.updateSquareStatus(num, SquareStatus.READY)
            }
        }
        return squares.map { sq ->
            if (sq.squareNumber in staleNumbers) sq.copy(status = SquareStatus.READY) else sq
        }
    }

    private fun observeTapsellAdState() {
        viewModelScope.launch {
            tapsellAdsManager.adState.collect { adState ->
                when (adState) {
                    is AdPlaybackState.Loading -> {
                        updateSquareStatus(adState.squareNumber, SquareStatus.LOADING)
                        _uiState.update {
                            it.copy(
                                errorMessage = null,
                                failedAdSquareNumber = null,
                                canRetryFailedAd = false
                            )
                        }
                    }
                    is AdPlaybackState.Playing -> {
                        updateSquareStatus(adState.squareNumber, SquareStatus.PLAYING)
                        _uiState.update {
                            it.copy(
                                activePlayingSquare = adState.squareNumber,
                                errorMessage = null,
                                failedAdSquareNumber = null,
                                canRetryFailedAd = false
                            )
                        }
                    }
                    is AdPlaybackState.Completed -> {
                        _uiState.update {
                            it.copy(
                                activePlayingSquare = null,
                                failedAdSquareNumber = null,
                                canRetryFailedAd = false
                            )
                        }
                    }
                    is AdPlaybackState.Error -> {
                        updateSquareStatus(adState.squareNumber, SquareStatus.FAILED)
                        _uiState.update {
                            it.copy(
                                errorMessage = adState.message,
                                activePlayingSquare = null,
                                failedAdSquareNumber = adState.squareNumber,
                                canRetryFailedAd = adState.isRetryable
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
        _uiState.update {
            it.copy(
                currentScreen = screen,
                errorMessage = null,
                infoMessage = null,
                failedPurchaseProduct = null,
                canRetryPurchase = false,
                purchaseMessageTone = null
            )
        }
        if (screen == AppScreen.PRIZES) {
            loadRewardsData()
        } else if (screen == AppScreen.LEADERBOARD) {
            loadLeaderboard()
        } else if (screen == AppScreen.MEMBERSHIP) {
            loadMembershipData()
        } else if (screen == AppScreen.RECEIPTS) {
            val uid = _uiState.value.currentUser?.id.orEmpty()
            if (uid.isNotBlank() && receiptsObserverJob?.isActive != true) {
                observeReceiptsForUser(uid)
            }
        } else if (screen == AppScreen.SQUARES) {
            val user = _uiState.value.currentUser
            if (user != null) {
                val ageMs = System.currentTimeMillis() - prefs.lastFullRefreshAtMs
                if (prefs.lastFullRefreshAtMs == 0L || ageMs > 10 * 60 * 1000L) {
                    refreshData()
                } else {
                    refreshLocalSquaresState(user.id)
                }
            }
        }
    }

    private fun refreshLocalSquaresState(userId: String) {
        viewModelScope.launch {
            val cycle = backendRepository.ensureActiveCycle(userId)
            val localSquares = recoverStaleTransientSquares(userId, backendRepository.getLocalSquares(userId))
            val pendingCount = backendRepository.getPendingSyncCount(userId)
            _uiState.update {
                it.copy(
                    dailyCycle = cycle,
                    squares = localSquares,
                    pendingSyncCount = pendingCount,
                    hasCompletedFirstBatchSync = prefs.hasCompletedFirstBatchSync
                )
            }
        }
    }

    fun refreshData() {
        val user = _uiState.value.currentUser ?: return
        prefs.lastFullRefreshAtMs = System.currentTimeMillis()
        refreshAdBanners(force = true)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val cycle = backendRepository.ensureActiveCycle(user.id)
            val squares = recoverStaleTransientSquares(user.id, backendRepository.getSquares(user.id))
            val pendingCount = backendRepository.getPendingSyncCount(user.id)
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

            _uiState.update {
                it.copy(
                    dailyCycle = cycle,
                    squares = squares,
                    prizes = prizes,
                    activeCompetition = activeComp ?: it.activeCompetition,
                    activeAnnouncement = activeAnn,
                    currentUser = updatedUser,
                    pendingSyncCount = pendingCount,
                    hasCompletedFirstBatchSync = prefs.hasCompletedFirstBatchSync,
                    isLoading = false
                )
            }
            launch(Dispatchers.Main) {
                tapsellAdsManager.initializeSdk()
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
            val cachedAppearance = backendRepository.getCachedRewardAppearance()

            _uiState.update {
                it.copy(
                    isRewardsLoading = true,
                    rewardsErrorMessage = null,
                    selectedCategorySlug = categorySlug,
                    rewardAppearance = cachedAppearance,
                    userClaimsHistory = if (it.userClaimsHistory.isEmpty() && cachedClaims.isNotEmpty()) cachedClaims else it.userClaimsHistory
                )
            }

            // Image is fixed inside the app, so fetch only the lightweight caption text + claims history
            val appearanceRes = backendRepository.fetchRewardAppearance()
            val updatedAppearance = if (appearanceRes is Result.Success) {
                appearanceRes.data
            } else {
                cachedAppearance
            }

            var claimsHistory = cachedClaims
            var isClaimsOffline = false
            var claimsErr: String? = null
            if (user != null && user.id.isNotBlank()) {
                val claimsRes = backendRepository.fetchUserClaimsHistory(user.id)
                if (claimsRes is Result.Success) {
                    claimsHistory = claimsRes.data
                    isClaimsOffline = false
                } else {
                    claimsHistory = cachedClaims
                    isClaimsOffline = cachedClaims.isNotEmpty()
                    if (cachedClaims.isEmpty() && claimsRes is Result.Error) {
                        claimsErr = claimsRes.message
                    }
                }
            }

            _uiState.update {
                it.copy(
                    rewardAppearance = updatedAppearance,
                    userClaimsHistory = claimsHistory,
                    isClaimsHistoryOffline = isClaimsOffline,
                    isRewardsLoading = false,
                    rewardsErrorMessage = claimsErr
                )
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
                it.copy(infoMessage = "این مربع در این دوره تکمیل شده و امتیاز آن روی سرور ثبت شده است.")
            }
            return
        }

        if (square.status == SquareStatus.PENDING_SYNC) {
            _uiState.update {
                it.copy(infoMessage = "این مربع مشاهده شده و در صف ارسال است. برای ثبت امتیاز روی دکمه «ارسال» بزنید.")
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

        // Request Rewarded Video Ad via official Tapsell Plus SDK manager
        tapsellAdsManager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = square.squareNumber,
            scope = viewModelScope,
            onReadyToShow = {
                // Video ad opened natively by Tapsell Plus SDK
            },
            onRewarded = { rewardNonce ->
                handleVerifiedAdCompletion(square.squareNumber, 15, rewardNonce)
            },
            onError = {
                // Error state and square status are updated via observeTapsellAdState().
            }
        )
    }

    fun retryFailedSquare(activity: Activity) {
        val failedNum = _uiState.value.failedAdSquareNumber ?: return
        val targetSquare = _uiState.value.squares.find { it.squareNumber == failedNum }
            ?: AdSquare(squareNumber = failedNum, status = SquareStatus.FAILED)
        clearMessages()
        onSquareClicked(activity, targetSquare)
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
     * Saves completion locally in Room with ZERO immediate server requests to conserve server quota.
     * Points are sent in ONE batch when the user taps the Send button (or automatically at midnight).
     */
    fun onAdWatchedCompletely(squareNumber: Int, durationSeconds: Int) {
        tapsellAdsManager.notifyAdCompleted(squareNumber, durationSeconds) { rewardNonce ->
            handleVerifiedAdCompletion(squareNumber, durationSeconds, rewardNonce)
        }
    }

    private fun handleVerifiedAdCompletion(
        squareNumber: Int,
        durationSeconds: Int,
        rewardNonce: String
    ) {
        val user = _uiState.value.currentUser ?: return
        viewModelScope.launch {
            when (val result = backendRepository.queueCompletedSquareLocally(
                userId = user.id,
                squareNumber = squareNumber,
                rewardNonce = rewardNonce,
                adDurationSeconds = durationSeconds
            )) {
                is Result.Success -> {
                    val pendingCount = result.data
                    val squares = backendRepository.getLocalSquares(user.id)
                    val cycle = backendRepository.ensureActiveCycle(user.id)
                    val hasDoneFirst = prefs.hasCompletedFirstBatchSync
                    com.example.SquaresSyncScheduler.scheduleMidnightSync(getApplication())

                    val hint = if (!hasDoneFirst && pendingCount < 5) {
                        val rem = 5 - pendingCount
                        "مربع ذخیره شد ($pendingCount در صف ارسال). برای اولین ارسال، $rem مربع دیگر ببینید و سپس دکمه «ارسال» را بزنید."
                    } else {
                        "مربع ذخیره شد ($pendingCount مربع آماده ارسال). برای ثبت امتیاز روی دکمه «ارسال» بزنید؛ در غیر این صورت تا ساعت ۱۲ شب خودکار ارسال می‌شود."
                    }

                    _uiState.update {
                        it.copy(
                            squares = squares,
                            dailyCycle = cycle,
                            pendingSyncCount = pendingCount,
                            hasCompletedFirstBatchSync = hasDoneFirst,
                            isLoading = false,
                            activePlayingSquare = null,
                            failedAdSquareNumber = null,
                            canRetryFailedAd = false,
                            errorMessage = null,
                            infoMessage = hint
                        )
                    }
                    tapsellAdsManager.resetState()
                }
                is Result.Error -> {
                    updateSquareStatus(squareNumber, SquareStatus.FAILED)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activePlayingSquare = null,
                            failedAdSquareNumber = squareNumber,
                            canRetryFailedAd = true,
                            errorMessage = result.message
                        )
                    }
                    tapsellAdsManager.resetState()
                }
            }
        }
    }

    /**
     * Submits ALL locally queued squares in ONE single batch request to the server.
     * First-time manual submission requires at least 5 watched squares; subsequent sends allow any count >= 1.
     */
    fun submitPendingSquares() {
        val user = _uiState.value.currentUser ?: return
        if (_uiState.value.isSubmittingPendingBatch) return

        viewModelScope.launch {
            val pendingCount = backendRepository.getPendingSyncCount(user.id)
            if (pendingCount == 0) {
                _uiState.update {
                    it.copy(
                        pendingSyncCount = 0,
                        infoMessage = "مربع آماده‌ای برای ارسال وجود ندارد."
                    )
                }
                return@launch
            }
            if (!prefs.hasCompletedFirstBatchSync && pendingCount < 5) {
                val remaining = 5 - pendingCount
                _uiState.update {
                    it.copy(
                        pendingSyncCount = pendingCount,
                        errorMessage = "برای اولین ارسال باید حداقل ۵ مربع مشاهده کنید ($remaining مربع دیگر باقی مانده است). پس از اولین ارسال، محدودیت حذف می‌شود."
                    )
                }
                return@launch
            }

            _uiState.update { it.copy(isSubmittingPendingBatch = true, errorMessage = null, infoMessage = null) }
            when (val res = backendRepository.submitPendingSquaresBatch(user.id, forceIgnoreMinCount = false)) {
                is Result.Success -> {
                    val data = res.data
                    val updatedUser = user.copy(totalScore = data.newTotalScore)
                    val localSquares = backendRepository.getLocalSquares(user.id)
                    val cycle = backendRepository.ensureActiveCycle(user.id)
                    com.example.SquaresSyncScheduler.cancelMidnightSync(getApplication())

                    _uiState.update {
                        it.copy(
                            currentUser = updatedUser,
                            squares = localSquares,
                            dailyCycle = cycle,
                            pendingSyncCount = 0,
                            hasCompletedFirstBatchSync = prefs.hasCompletedFirstBatchSync,
                            isSubmittingPendingBatch = false,
                            awardedPointsModal = if (data.awardedPoints > 0) data.awardedPoints else null,
                            infoMessage = data.message
                        )
                    }
                }
                is Result.Error -> {
                    _uiState.update {
                        it.copy(
                            isSubmittingPendingBatch = false,
                            pendingSyncCount = backendRepository.getPendingSyncCount(user.id),
                            errorMessage = res.message
                        )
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
        _uiState.update {
            it.copy(
                errorMessage = null,
                infoMessage = null,
                failedAdSquareNumber = null,
                canRetryFailedAd = false,
                failedPurchaseProduct = null,
                canRetryPurchase = false,
                purchaseMessageTone = null
            )
        }
    }

    fun showErrorMessage(message: String) {
        _uiState.update { it.copy(errorMessage = message, infoMessage = null) }
    }

    fun clearAuthMessages() {
        _authUiState.update { it.copy(errorMessage = null, infoMessage = null) }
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
                            currentScreen = AppScreen.SQUARES,
                            infoMessage = "خوش آمدید ${user.firstName.ifBlank { "کاربر" }} عزیز! باتوجه، خواهشاً با اینترنت ایرانسل وارد برنامه شوید."
                        )
                    }
                    com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
                    com.example.WelcomeNotificationHelper.showWelcomeNotification(
                        context = getApplication(),
                        firstName = user.firstName.ifBlank { cleanFirstName },
                        lastName = user.lastName.ifBlank { cleanLastName },
                        phoneNumber = user.phoneNumber.ifBlank { cleanPhone }
                    )
                    com.example.WelcomeVoicePlayer.playWelcomeVoice(getApplication())
                    observeReceiptsForUser(user.id)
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
                            currentScreen = AppScreen.SQUARES,
                            infoMessage = "خوش آمدید ${user.firstName.ifBlank { "کاربر" }} عزیز! باتوجه، خواهشاً با اینترنت ایرانسل وارد برنامه شوید."
                        )
                    }
                    com.example.CompetitionReminderManager.onUserAuthenticated(getApplication())
                    com.example.WelcomeNotificationHelper.showWelcomeNotification(
                        context = getApplication(),
                        firstName = user.firstName.ifBlank { state.firstName },
                        lastName = user.lastName.ifBlank { state.lastName },
                        phoneNumber = user.phoneNumber.ifBlank { state.phoneNumber }
                    )
                    com.example.WelcomeVoicePlayer.playWelcomeVoice(getApplication())
                    observeReceiptsForUser(user.id)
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
        com.example.SquaresSyncScheduler.cancelMidnightSync(getApplication())
        receiptsObserverJob?.cancel()
        receiptsObserverJob = null
        prefs.clearSession()
        _uiState.update {
            MainUiState(
                currentScreen = AppScreen.AUTH,
                loginNotification = cachedLogin ?: currentLoginNotif,
                activePaymentMode = paymentModeManager.activeMode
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
            val productsResult = backendRepository.fetchStoreProducts()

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

            val loadedProducts = if (productsResult is Result.Success && productsResult.data.isNotEmpty()) {
                productsResult.data
                    .map(::normalizeStoreProductForMyket)
                    .sortedBy { it.sortOrder }
            } else {
                canonicalFallbackStoreProducts()
            }

            _uiState.update {
                it.copy(
                    panels = panelsList,
                    userMembership = memObj,
                    storeProducts = loadedProducts,
                    isMembershipLoading = false
                )
            }
        }
    }

    fun canonicalFallbackStoreProducts(): List<StoreProduct> = listOf(
        StoreProduct(
            id = "pkg_upgrade_silver",
            title = "پنل نقره‌ای",
            description = "ارتقای دائمی سطح حساب به نقره‌ای: هر مربع تبلیغ و هر مربع خریداری‌شده با ضریب ۳ برابری محاسبه می‌شود (۳ امتیاز به ازای هر مربع).",
            productType = "ACCOUNT_UPGRADE",
            unitsGranted = 3,
            priceToman = 70_000L,
            myketSku = MyketBillingManager.SKU_UPGRADE_SILVER,
            badge = "ضریب ۳X",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 1
        ),
        StoreProduct(
            id = "pkg_upgrade_gold",
            title = "پنل طلایی",
            description = "بالاترین سطح عضویت ویژه طلایی: هر مربع تبلیغ و هر مربع خریداری‌شده با ضریب ۶ برابری محاسبه می‌شود (۶ امتیاز به ازای هر مربع).",
            productType = "ACCOUNT_UPGRADE",
            unitsGranted = 6,
            priceToman = 120_000L,
            myketSku = MyketBillingManager.SKU_UPGRADE_GOLD,
            badge = "ضریب ۶X",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 2
        ),
        StoreProduct(
            id = "pkg_squares_100",
            title = "بازگشایی ۱۰۰ مربع و افزایش امتیاز",
            description = "بازگشایی آنی ۱۰۰ مربع و افزایش مستقیم امتیاز طبق ضریب عضویت فعلی شما.",
            productType = "SQUARE_UNLOCK",
            unitsGranted = 100,
            priceToman = 80_000L,
            myketSku = MyketBillingManager.SKU_SQUARES_100,
            badge = "پرفروش",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 3
        ),
        StoreProduct(
            id = "pkg_squares_50",
            title = "بازگشایی ۵۰ مربع",
            description = "بازگشایی آنی ۵۰ مربع و افزایش مستقیم امتیاز طبق ضریب عضویت فعلی شما.",
            productType = "SQUARE_UNLOCK",
            unitsGranted = 50,
            priceToman = 45_000L,
            myketSku = MyketBillingManager.SKU_SQUARES_50,
            badge = "به‌صرفه",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 4
        )
    )

    private val pendingVerificationPurchases = mutableMapOf<String, PurchaseData>()

    private fun normalizeStoreProductForMyket(product: StoreProduct): StoreProduct {
        val canonicalSku = when {
            product.myketSku == MyketBillingManager.SKU_UPGRADE_GOLD || product.id == "pkg_upgrade_gold" ->
                MyketBillingManager.SKU_UPGRADE_GOLD
            product.myketSku == MyketBillingManager.SKU_UPGRADE_SILVER || product.id == "pkg_upgrade_silver" ->
                MyketBillingManager.SKU_UPGRADE_SILVER
            product.myketSku == MyketBillingManager.SKU_SQUARES_100 || product.id == "pkg_squares_100" ->
                MyketBillingManager.SKU_SQUARES_100
            product.myketSku == MyketBillingManager.SKU_SQUARES_50 || product.id == "pkg_squares_50" ->
                MyketBillingManager.SKU_SQUARES_50
            else -> product.myketSku
        }
        return if (canonicalSku in MyketBillingManager.ALL_SKUS) {
            product.copy(myketSku = canonicalSku, isReadyInMyket = true)
        } else {
            product
        }
    }

    fun retryFailedPurchase(activity: Activity) {
        val product = _uiState.value.failedPurchaseProduct ?: return
        clearMessages()
        purchaseStoreProduct(activity, product)
    }

    fun purchaseStoreProduct(activity: Activity, rawProduct: StoreProduct) {
        val product = normalizeStoreProductForMyket(rawProduct)
        val user = _uiState.value.currentUser ?: return
        if (_uiState.value.purchasingProductId != null) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    purchasingProductId = product.id,
                    errorMessage = null,
                    infoMessage = null,
                    failedPurchaseProduct = null,
                    canRetryPurchase = false,
                    purchaseMessageTone = null
                )
            }

            // If this product was already paid on Myket and only server verification failed previously,
            // retry verification directly without charging the user again.
            val cachedPaid = pendingVerificationPurchases[product.myketSku]
            if (cachedPaid != null) {
                verifyAndApplyMyketPurchase(user, product, cachedPaid)
                return@launch
            }

            when (val billRes = billingManager.launchPurchaseFlow(
                activity = activity,
                sku = product.myketSku,
                isReadyInMyket = product.isReadyInMyket,
                developerPayload = user.id
            )) {
                is BillingResult.Success -> {
                    val pData = billRes.data
                    if (pData == null || pData.purchaseToken.isBlank()) {
                        _uiState.update {
                            it.copy(
                                purchasingProductId = null,
                                errorMessage = "اطلاعات خرید از مایکت دریافت نشد. لطفاً دوباره تلاش کنید.",
                                failedPurchaseProduct = product,
                                canRetryPurchase = true,
                                purchaseMessageTone = FeedbackTone.ERROR
                            )
                        }
                        return@launch
                    }
                    verifyAndApplyMyketPurchase(user, product, pData)
                }
                is BillingResult.Canceled -> {
                    _uiState.update {
                        it.copy(
                            purchasingProductId = null,
                            errorMessage = billRes.message,
                            failedPurchaseProduct = product,
                            canRetryPurchase = true,
                            purchaseMessageTone = FeedbackTone.INFO
                        )
                    }
                }
                is BillingResult.MyketNotInstalled -> {
                    _uiState.update {
                        it.copy(
                            purchasingProductId = null,
                            errorMessage = billRes.message,
                            failedPurchaseProduct = product,
                            canRetryPurchase = true,
                            purchaseMessageTone = FeedbackTone.ERROR
                        )
                    }
                }
                is BillingResult.UnderPreparation -> {
                    _uiState.update {
                        it.copy(
                            purchasingProductId = null,
                            errorMessage = billRes.message,
                            failedPurchaseProduct = null,
                            canRetryPurchase = false,
                            purchaseMessageTone = FeedbackTone.INFO
                        )
                    }
                }
                is BillingResult.Error -> {
                    if (MyketBillingManager.isItemAlreadyOwned(billRes.responseCode)) {
                        val owned = billingManager.queryPurchases()
                            .firstOrNull { it.productId == product.myketSku }
                        if (owned != null && owned.purchaseToken.isNotBlank()) {
                            verifyAndApplyMyketPurchase(user, product, owned)
                            return@launch
                        }
                    }
                    _uiState.update {
                        it.copy(
                            purchasingProductId = null,
                            errorMessage = billRes.message,
                            failedPurchaseProduct = if (billRes.isRetryable) product else null,
                            canRetryPurchase = billRes.isRetryable,
                            purchaseMessageTone = FeedbackTone.ERROR
                        )
                    }
                }
            }
        }
    }

    private suspend fun verifyAndApplyMyketPurchase(
        user: User,
        product: StoreProduct,
        pData: PurchaseData
    ) {
        pendingVerificationPurchases[product.myketSku] = pData
        when (val verifyRes = backendRepository.verifyStorePurchase(
            userId = user.id,
            productId = product.id,
            purchaseToken = pData.purchaseToken,
            orderId = pData.orderId,
            packageName = pData.packageName,
            purchaseData = pData.rawPurchaseData,
            signature = pData.signature
        )) {
            is Result.Success -> {
                pendingVerificationPurchases.remove(product.myketSku)
                val json = verifyRes.data
                val newScore = json.optInt("newTotalScore", user.totalScore)
                val awardedPoints = json.optInt("awardedPoints", 0)
                val newPanel = json.optString("panelType", user.panelType)
                val newMult = json.optInt("multiplier", user.multiplier)
                val msg = json.optString("message").ifBlank { "خرید شما با موفقیت تایید و فعال شد." }

                val updatedUser = user.copy(
                    totalScore = newScore,
                    panelType = newPanel,
                    multiplier = newMult
                )
                prefs.totalScore = newScore
                prefs.saveMembershipSession(newPanel, newMult)
                database.userDao().updateScore(user.id, newScore)

                val realReceipt = PaymentReceipt(
                    receiptId = "rcpt_${pData.purchaseToken.take(12)}_${System.currentTimeMillis()}",
                    userId = user.id,
                    productId = product.id,
                    productTitle = product.title,
                    productType = product.productType,
                    amountToman = product.priceToman,
                    trackingNumber = pData.orderId.ifBlank { pData.purchaseToken.take(16) },
                    transactionId = pData.purchaseToken,
                    description = "خرید تاییدشده «${product.title}» از طریق درگاه رسمی مایکت",
                    paymentMethod = PaymentReceipt.PAYMENT_METHOD_MYKET,
                    paidAtMs = System.currentTimeMillis(),
                    isTest = false,
                    multiplierApplied = newMult,
                    pointsAwarded = awardedPoints,
                    statusLabel = "موفق"
                )
                receiptRepository.saveReceipt(realReceipt)

                if (MyketBillingManager.isConsumableSku(product.myketSku) || product.productType == "SQUARE_UNLOCK") {
                    billingManager.consumePurchase(
                        purchaseToken = pData.purchaseToken,
                        rawPurchaseData = pData.rawPurchaseData,
                        signature = pData.signature
                    )
                    val refreshedSquares = backendRepository.getSquares(user.id)
                    _uiState.update {
                        it.copy(
                            currentUser = updatedUser,
                            squares = refreshedSquares,
                            purchasingProductId = null,
                            failedPurchaseProduct = null,
                            canRetryPurchase = false,
                            purchaseMessageTone = FeedbackTone.SUCCESS,
                            infoMessage = msg,
                            awardedPointsModal = if (awardedPoints > 0) awardedPoints else it.awardedPointsModal,
                            activeReceipt = realReceipt,
                            receiptActionMessage = null,
                            receiptActionIsError = false
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            currentUser = updatedUser,
                            purchasingProductId = null,
                            failedPurchaseProduct = null,
                            canRetryPurchase = false,
                            purchaseMessageTone = FeedbackTone.SUCCESS,
                            infoMessage = msg,
                            activeReceipt = realReceipt,
                            receiptActionMessage = null,
                            receiptActionIsError = false
                        )
                    }
                    loadMembershipData()
                }
            }
            is Result.Error -> {
                _uiState.update {
                    it.copy(
                        purchasingProductId = null,
                        errorMessage = "${verifyRes.message} (پرداخت شما محفوظ است؛ برای تکمیل فعال‌سازی روی تلاش مجدد بزنید.)",
                        failedPurchaseProduct = product,
                        canRetryPurchase = true,
                        purchaseMessageTone = FeedbackTone.ERROR
                    )
                }
            }
        }
    }

    // ====================================================================
    // Offline Official Digital Payment Receipts (PNG image only)
    // ====================================================================

    private fun observeReceiptsForUser(userId: String) {
        if (userId.isBlank()) return
        receiptsObserverJob?.cancel()
        receiptsObserverJob = viewModelScope.launch {
            receiptRepository.observeReceiptsForUser(userId).collect { list ->
                _uiState.update { it.copy(paymentReceipts = list) }
            }
        }
    }

    fun openReceipt(receipt: PaymentReceipt) {
        if (receipt.isTest) return
        _uiState.update {
            it.copy(
                activeReceipt = receipt,
                receiptActionMessage = null,
                receiptActionIsError = false
            )
        }
    }

    fun dismissReceipt() {
        _uiState.update {
            it.copy(
                activeReceipt = null,
                receiptActionMessage = null,
                receiptActionIsError = false
            )
        }
    }

    fun clearReceiptActionMessage() {
        _uiState.update {
            it.copy(receiptActionMessage = null, receiptActionIsError = false)
        }
    }

    fun saveReceiptToGallery(receipt: PaymentReceipt) {
        if (receipt.isTest || _uiState.value.isExportingReceipt) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isExportingReceipt = true, receiptActionMessage = null, receiptActionIsError = false)
            }
            val res = ReceiptStorageAndShare.saveToGallery(getApplication(), receipt)
            res.fold(
                onSuccess = { exported ->
                    _uiState.update {
                        it.copy(
                            isExportingReceipt = false,
                            receiptActionMessage = exported.savedLocationMessage,
                            receiptActionIsError = false
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isExportingReceipt = false,
                            receiptActionMessage = "خطا در ذخیره تصویر رسید: ${err.message ?: "نامشخص"}",
                            receiptActionIsError = true
                        )
                    }
                }
            )
        }
    }

    fun shareReceipt(
        receipt: PaymentReceipt,
        onIntentReady: (android.content.Intent) -> Unit
    ) {
        if (receipt.isTest || _uiState.value.isExportingReceipt) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isExportingReceipt = true, receiptActionMessage = null, receiptActionIsError = false)
            }
            val res = ReceiptStorageAndShare.prepareShareIntent(getApplication(), receipt)
            res.fold(
                onSuccess = { chooserIntent ->
                    _uiState.update {
                        it.copy(
                            isExportingReceipt = false,
                            receiptActionMessage = "تصویر رسید آماده اشتراک‌گذاری شد.",
                            receiptActionIsError = false
                        )
                    }
                    onIntentReady(chooserIntent)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isExportingReceipt = false,
                            receiptActionMessage = "خطا در آماده‌سازی تصویر رسید: ${err.message ?: "نامشخص"}",
                            receiptActionIsError = true
                        )
                    }
                }
            )
        }
    }

    fun deleteReceipt(receiptId: String) {
        viewModelScope.launch {
            receiptRepository.deleteReceipt(receiptId)
            _uiState.update { state ->
                if (state.activeReceipt?.receiptId == receiptId) {
                    state.copy(activeReceipt = null)
                } else {
                    state
                }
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

    override fun onCleared() {
        super.onCleared()
        billingManager.endConnection()
    }
}



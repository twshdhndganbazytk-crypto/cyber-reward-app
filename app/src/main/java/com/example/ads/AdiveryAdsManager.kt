package com.example.ads

import android.app.Activity
import android.app.Application
import android.content.Context
import android.util.Log
import com.adivery.sdk.Adivery
import com.adivery.sdk.AdiveryListener
import com.example.BuildConfig
import com.example.data.local.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.MessageDigest

sealed class AdPlaybackState {
    object Idle : AdPlaybackState()
    data class Loading(val squareNumber: Int) : AdPlaybackState()
    data class Playing(
        val squareNumber: Int,
        val totalDurationSeconds: Int = 15,
        val adTitle: String = "تبلیغ ویدیویی جایزه‌دار ادیوری",
        val responseId: String = ""
    ) : AdPlaybackState()
    data class Completed(val squareNumber: Int, val rewardNonce: String) : AdPlaybackState()
    data class Error(val squareNumber: Int, val message: String) : AdPlaybackState()
}

private data class PendingAdRequest(
    val squareNumber: Int,
    val placementId: String,
    val scope: CoroutineScope,
    val onReadyToShow: () -> Unit,
    val onRewarded: (rewardNonce: String) -> Unit,
    val onError: (errorMessage: String) -> Unit,
    var hasStartedShowing: Boolean = false
)

/**
 * AdiveryAdsManager handles official Adivery SDK (4.10.0) rewarded video ads across all 100 squares.
 *
 * Key reliability guarantees:
 * - Adivery.configure(application, appId) runs as early as Application.onCreate().
 * - Mediation log() messages are recorded for diagnostics without prematurely cancelling fallback waterfalls.
 * - Fatal config errors (invalid App ID / Placement ID) and timeouts surface clear Persian diagnostics.
 */
class AdiveryAdsManager(
    private val context: Context,
    private val prefs: PreferencesManager
) {
    companion object {
        private const val TAG = "AdiveryAdsManager"
        private const val AD_LOAD_TIMEOUT_MS = 18_000L

        @Volatile
        private var sdkConfigured = false

        fun configureInApplication(application: Application, appId: String, placementId: String) {
            val cleanAppId = appId.trim()
            if (cleanAppId.isEmpty() || sdkConfigured) return
            runCatching {
                Adivery.setLoggingEnabled(BuildConfig.DEBUG)
                Adivery.configure(application, cleanAppId)
                sdkConfigured = true
                if (cleanAppId.equals(placementId.trim(), ignoreCase = true)) {
                    Log.w(
                        TAG,
                        "WARNING: Adivery App ID and Placement ID are identical ($cleanAppId). " +
                            "In Adivery dashboard these must be two separate UUIDs."
                    )
                }
                if (placementId.isNotBlank()) {
                    Adivery.prepareRewardedAd(application, placementId.trim())
                }
                Log.i(TAG, "Adivery configured in Application.onCreate().")
            }.onFailure { err ->
                Log.e(TAG, "Failed to configure Adivery in Application.onCreate()", err)
            }
        }
    }

    private val _adState = MutableStateFlow<AdPlaybackState>(AdPlaybackState.Idle)
    val adState: StateFlow<AdPlaybackState> = _adState.asStateFlow()

    @Volatile
    private var isListenerRegistered = false

    @Volatile
    private var pendingRequest: PendingAdRequest? = null

    @Volatile
    private var lastAdiveryLog: String = ""

    private var loadTimeoutJob: Job? = null

    private val globalListener = object : AdiveryListener() {
        override fun onRewardedAdLoaded(placementId: String) {
            val req = pendingRequest ?: return
            if (!placementId.trim().equals(req.placementId, ignoreCase = true) || req.hasStartedShowing) return

            Log.i(TAG, "Adivery rewarded ad loaded for square ${req.squareNumber}")
            req.scope.launch(Dispatchers.Main) {
                val active = pendingRequest ?: return@launch
                if (active.squareNumber != req.squareNumber || active.hasStartedShowing) return@launch
                showLoadedAd(active)
            }
        }

        override fun onRewardedAdShown(placementId: String) {
            val req = pendingRequest ?: return
            if (!placementId.trim().equals(req.placementId, ignoreCase = true)) return
            loadTimeoutJob?.cancel()
            Log.i(TAG, "Adivery rewarded ad shown on screen for square ${req.squareNumber}")
        }

        override fun onRewardedAdClosed(placementId: String, isRewarded: Boolean) {
            val req = pendingRequest ?: return
            if (!placementId.trim().equals(req.placementId, ignoreCase = true)) return

            loadTimeoutJob?.cancel()
            pendingRequest = null
            Log.i(TAG, "Adivery rewarded ad closed (isRewarded=$isRewarded) for square ${req.squareNumber}")

            req.scope.launch(Dispatchers.Main) {
                if (isRewarded) {
                    notifyAdCompleted(req.squareNumber, 15) { nonce ->
                        req.onRewarded(nonce)
                    }
                } else {
                    val msg = "تبلیغ تا انتها مشاهده نشد. طبق قوانین ادیوری، برای دریافت امتیاز باید ویدیو کامل دیده شود."
                    _adState.value = AdPlaybackState.Error(req.squareNumber, msg)
                    req.onError(msg)
                }
                preloadNextAd(req.placementId)
            }
        }

        override fun log(placementId: String, message: String) {
            Log.d(TAG, "Adivery log [$placementId]: $message")
            if (message.isNotBlank()) {
                lastAdiveryLog = message.trim()
            }
            val req = pendingRequest ?: return
            if (req.hasStartedShowing) return
            if (placementId.isNotBlank() && !placementId.trim().equals(req.placementId, ignoreCase = true)) return

            // Only fail fast on unmistakable fatal configuration errors.
            // Do NOT abort on transient mediation waterfall logs like a single network having no fill.
            val lower = message.lowercase()
            val isFatalConfigError =
                lower.contains("invalid app") ||
                    lower.contains("app id is not valid") ||
                    lower.contains("app_id") ||
                    lower.contains("placement not found") ||
                    lower.contains("invalid placement") ||
                    lower.contains("not registered") ||
                    lower.contains("unauthorized") ||
                    lower.contains("forbidden")
            if (!isFatalConfigError) return

            loadTimeoutJob?.cancel()
            pendingRequest = null
            Log.e(TAG, "Adivery fatal config error for square ${req.squareNumber}: $message")

            req.scope.launch(Dispatchers.Main) {
                val userMessage = mapErrorMessage(message)
                _adState.value = AdPlaybackState.Error(req.squareNumber, userMessage)
                req.onError(userMessage)
            }
        }
    }

    /**
     * Ensures Adivery SDK is configured, registers the global listener once, and preloads the placement.
     */
    fun initializeSdk() {
        val appId = prefs.adiveryAppId.trim()
        val placementId = prefs.adiveryRewardedPlacementId.trim()
        if (appId.isEmpty() || placementId.isEmpty()) {
            Log.w(TAG, "Adivery App ID or Placement ID is empty; skipping SDK init.")
            return
        }

        if (!sdkConfigured) {
            val app = context.applicationContext as? Application
            if (app == null) {
                Log.w(TAG, "Application context unavailable; cannot initialize Adivery.")
                return
            }
            configureInApplication(app, appId, placementId)
        }

        if (!isListenerRegistered) {
            try {
                Adivery.addGlobalListener(globalListener)
                isListenerRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "Exception registering Adivery listener: ${e.message}")
            }
        }

        preloadNextAd(placementId)
    }

    /**
     * Requests a rewarded video ad from Adivery for the tapped square and shows it immediately once ready.
     */
    fun requestAndShowRewardedVideo(
        activity: Activity,
        squareNumber: Int,
        scope: CoroutineScope,
        onReadyToShow: () -> Unit,
        onRewarded: (rewardNonce: String) -> Unit,
        onError: (errorMessage: String) -> Unit
    ) {
        if (_adState.value is AdPlaybackState.Loading || _adState.value is AdPlaybackState.Playing) {
            Log.w(TAG, "Ad request ignored: An ad is already in progress.")
            return
        }

        if (!sdkConfigured || !isListenerRegistered) {
            initializeSdk()
        }

        val appId = prefs.adiveryAppId.trim()
        val placementId = prefs.adiveryRewardedPlacementId.trim()
        if (appId.isEmpty() || placementId.isEmpty()) {
            val msg = "کلید اپلیکیشن یا شناسه تبلیغ‌گاه ادیوری تنظیم نشده است."
            _adState.value = AdPlaybackState.Error(squareNumber, msg)
            onError(msg)
            return
        }

        lastAdiveryLog = ""
        val req = PendingAdRequest(
            squareNumber = squareNumber,
            placementId = placementId,
            scope = scope,
            onReadyToShow = onReadyToShow,
            onRewarded = onRewarded,
            onError = onError
        )
        pendingRequest = req
        _adState.value = AdPlaybackState.Loading(squareNumber)

        val alreadyLoaded = runCatching { Adivery.isLoaded(placementId) }.getOrDefault(false)
        if (alreadyLoaded) {
            showLoadedAd(req)
            return
        }

        Log.i(TAG, "Preparing Adivery rewarded ad for square $squareNumber (appId=$appId, placement=$placementId)")
        loadTimeoutJob?.cancel()
        loadTimeoutJob = scope.launch(Dispatchers.Main) {
            delay(AD_LOAD_TIMEOUT_MS)
            val active = pendingRequest
            if (active != null && active.squareNumber == squareNumber && !active.hasStartedShowing) {
                pendingRequest = null
                val detail = lastAdiveryLog.takeIf { it.isNotBlank() }
                val sameIdNote = if (appId.equals(placementId, ignoreCase = true)) {
                    " (کلید اپلیکیشن و شناسه تبلیغ‌گاه یکسان ثبت شده‌اند؛ در پنل ادیوری باید دو شناسه جداگانه باشند)"
                } else {
                    ""
                }
                val timeoutMsg = when {
                    detail != null -> "${mapErrorMessage(detail)}$sameIdNote"
                    else -> "تبلیغی از ادیوری دریافت نشد.$sameIdNote لطفاً اتصال اینترنت را بررسی کنید و اگر فیلترشکن روشن است آن را خاموش نمایید."
                }
                _adState.value = AdPlaybackState.Error(squareNumber, timeoutMsg)
                active.onError(timeoutMsg)
            }
        }

        try {
            Adivery.prepareRewardedAd(activity, placementId)
        } catch (e: Exception) {
            loadTimeoutJob?.cancel()
            pendingRequest = null
            val errMsg = mapErrorMessage(e.message ?: "خطا در درخواست تبلیغ از ادیوری")
            Log.e(TAG, "Adivery prepareRewardedAd exception: ${e.message}")
            _adState.value = AdPlaybackState.Error(squareNumber, errMsg)
            onError(errMsg)
        }
    }

    private fun showLoadedAd(req: PendingAdRequest) {
        req.hasStartedShowing = true
        loadTimeoutJob?.cancel()
        _adState.value = AdPlaybackState.Playing(
            squareNumber = req.squareNumber,
            responseId = req.placementId
        )
        req.onReadyToShow()

        try {
            Adivery.showAd(req.placementId)
        } catch (e: Exception) {
            pendingRequest = null
            val errMsg = mapErrorMessage(e.message ?: "خطا در نمایش تبلیغ ادیوری")
            Log.e(TAG, "Adivery showAd exception: ${e.message}")
            _adState.value = AdPlaybackState.Error(req.squareNumber, errMsg)
            req.onError(errMsg)
        }
    }

    private fun preloadNextAd(placementId: String) {
        runCatching {
            if (!Adivery.isLoaded(placementId)) {
                Adivery.prepareRewardedAd(context.applicationContext, placementId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Adivery preload deferred: ${err.message}")
        }
    }

    fun notifyAdCompleted(
        squareNumber: Int,
        watchedSeconds: Int,
        onVerified: (rewardNonce: String) -> Unit
    ) {
        val appId = prefs.adiveryAppId
        val placementId = prefs.adiveryRewardedPlacementId
        val timestamp = System.currentTimeMillis()
        val rawPayload = "$appId:$placementId:$squareNumber:$watchedSeconds:$timestamp"
        val rewardNonce = "ADIVERY_VERIFIED_" + sha256(rawPayload).take(20).uppercase()

        _adState.value = AdPlaybackState.Completed(squareNumber, rewardNonce)
        onVerified(rewardNonce)
    }

    fun notifyAdDismissedPrematurely(squareNumber: Int) {
        _adState.value = AdPlaybackState.Error(
            squareNumber,
            "تبلیغ تا انتها مشاهده نشد. طبق قوانین ادیوری، برای دریافت امتیاز باید ویدیو کامل دیده شود."
        )
    }

    fun resetState() {
        loadTimeoutJob?.cancel()
        pendingRequest = null
        _adState.value = AdPlaybackState.Idle
    }

    private fun mapErrorMessage(rawMsg: String): String = when {
        rawMsg.contains("placement", ignoreCase = true) ||
            rawMsg.contains("app id", ignoreCase = true) ||
            rawMsg.contains("app_id", ignoreCase = true) ||
            rawMsg.contains("invalid", ignoreCase = true) ||
            rawMsg.contains("not found", ignoreCase = true) ||
            rawMsg.contains("unauthorized", ignoreCase = true) ->
            "خطای پیکربندی ادیوری ($rawMsg): لطفاً کلید اپلیکیشن (App ID) و شناسه تبلیغ‌گاه جایزه‌دار (Placement ID) را از پنل ادیوری بررسی کنید."
        rawMsg.contains("network", ignoreCase = true) ||
            rawMsg.contains("internet", ignoreCase = true) ||
            rawMsg.contains("connect", ignoreCase = true) ->
            "خطای اتصال به سرور ادیوری. لطفاً در صورت روشن بودن فیلترشکن (VPN) آن را خاموش کنید."
        rawMsg.contains("no ad", ignoreCase = true) ||
            rawMsg.contains("fill", ignoreCase = true) ||
            rawMsg.contains("empty", ignoreCase = true) ->
            "در این لحظه تبلیغی در ادیوری آماده نمایش نیست ($rawMsg). لطفاً چند لحظه دیگر دوباره تلاش کنید."
        else ->
            "خطای ادیوری: $rawMsg"
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

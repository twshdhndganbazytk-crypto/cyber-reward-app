package com.example.ads

import android.app.Activity
import android.app.Application
import android.content.Context
import android.util.Log
import com.adivery.sdk.Adivery
import com.adivery.sdk.AdiveryListener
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
 * AdiveryAdsManager handles official Adivery SDK rewarded video ads across all 100 squares,
 * including safe initialization, preloading, single global listener management, timeout protection,
 * and SHA-256 reward verification nonces.
 */
class AdiveryAdsManager(
    private val context: Context,
    private val prefs: PreferencesManager
) {
    companion object {
        private const val TAG = "AdiveryAdsManager"
        private const val AD_LOAD_TIMEOUT_MS = 20_000L
    }

    private val _adState = MutableStateFlow<AdPlaybackState>(AdPlaybackState.Idle)
    val adState: StateFlow<AdPlaybackState> = _adState.asStateFlow()

    @Volatile
    private var isSdkInitialized = false

    @Volatile
    private var isListenerRegistered = false

    @Volatile
    private var pendingRequest: PendingAdRequest? = null
    private var loadTimeoutJob: Job? = null

    private val globalListener = object : AdiveryListener() {
        override fun onRewardedAdLoaded(placementId: String) {
            val req = pendingRequest ?: return
            if (placementId != req.placementId || req.hasStartedShowing) return

            Log.i(TAG, "Adivery rewarded ad loaded for square ${req.squareNumber}")
            req.scope.launch(Dispatchers.Main) {
                val active = pendingRequest ?: return@launch
                if (active.squareNumber != req.squareNumber || active.hasStartedShowing) return@launch
                showLoadedAd(active)
            }
        }

        override fun onRewardedAdShown(placementId: String) {
            val req = pendingRequest ?: return
            if (placementId != req.placementId) return
            loadTimeoutJob?.cancel()
            Log.i(TAG, "Adivery rewarded ad shown on screen for square ${req.squareNumber}")
        }

        override fun onRewardedAdClosed(placementId: String, isRewarded: Boolean) {
            val req = pendingRequest ?: return
            if (placementId != req.placementId) return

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
            val req = pendingRequest ?: return
            if (req.hasStartedShowing) return
            if (placementId.isNotBlank() && placementId != req.placementId) return

            val lower = message.lowercase()
            val isFailure = lower.contains("error") ||
                lower.contains("fail") ||
                lower.contains("no ad") ||
                lower.contains("no fill") ||
                lower.contains("invalid") ||
                lower.contains("not found") ||
                lower.contains("unable")
            if (!isFailure) return

            loadTimeoutJob?.cancel()
            pendingRequest = null
            Log.e(TAG, "Adivery ad failure for square ${req.squareNumber}: $message")

            req.scope.launch(Dispatchers.Main) {
                val userMessage = mapErrorMessage(message)
                _adState.value = AdPlaybackState.Error(req.squareNumber, userMessage)
                req.onError(userMessage)
            }
        }
    }

    /**
     * Initializes Adivery SDK once on the main thread and preloads the rewarded placement.
     */
    fun initializeSdk() {
        val appId = prefs.adiveryAppId.trim()
        val placementId = prefs.adiveryRewardedPlacementId.trim()
        if (appId.isEmpty() || placementId.isEmpty()) {
            Log.w(TAG, "Adivery App ID or Placement ID is empty; skipping SDK init.")
            return
        }

        if (!isSdkInitialized) {
            val app = context.applicationContext as? Application
            if (app == null) {
                Log.w(TAG, "Application context unavailable; cannot initialize Adivery.")
                return
            }
            try {
                Adivery.configure(app, appId)
                isSdkInitialized = true
                Log.i(TAG, "Adivery SDK initialized successfully.")
            } catch (e: Exception) {
                Log.w(TAG, "Exception during Adivery.configure: ${e.message}")
                return
            }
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
     * Requests a rewarded video ad from Adivery for the tapped square and shows it as soon as ready.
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

        if (!isSdkInitialized || !isListenerRegistered) {
            initializeSdk()
        }

        val placementId = prefs.adiveryRewardedPlacementId.trim()
        if (placementId.isEmpty()) {
            val msg = "شناسه تبلیغ‌گاه ادیوری تنظیم نشده است."
            _adState.value = AdPlaybackState.Error(squareNumber, msg)
            onError(msg)
            return
        }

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

        Log.i(TAG, "Preparing Adivery rewarded ad for square $squareNumber (placement=$placementId)")
        loadTimeoutJob?.cancel()
        loadTimeoutJob = scope.launch(Dispatchers.Main) {
            delay(AD_LOAD_TIMEOUT_MS)
            val active = pendingRequest
            if (active != null && active.squareNumber == squareNumber && !active.hasStartedShowing) {
                pendingRequest = null
                val timeoutMsg = "دریافت تبلیغ از ادیوری زمان‌بر شد. لطفاً اتصال اینترنت را بررسی و در صورت روشن بودن فیلترشکن آن را خاموش کنید."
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

    /**
     * Generates a SHA-256 verification nonce after the Adivery rewarded ad finishes completely.
     */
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
        rawMsg.contains("placement", ignoreCase = true) || rawMsg.contains("zone", ignoreCase = true) || rawMsg.contains("invalid", ignoreCase = true) ->
            "شناسه تبلیغ‌گاه یا کلید اپلیکیشن ادیوری نامعتبر است یا در پنل ادیوری فعال نیست."
        rawMsg.contains("network", ignoreCase = true) || rawMsg.contains("internet", ignoreCase = true) || rawMsg.contains("connect", ignoreCase = true) ->
            "خطای اتصال به سرور ادیوری. لطفاً در صورت روشن بودن فیلترشکن (VPN) آن را خاموش کنید."
        rawMsg.contains("no ad", ignoreCase = true) || rawMsg.contains("fill", ignoreCase = true) || rawMsg.contains("empty", ignoreCase = true) ->
            "در این لحظه تبلیغی در ادیوری آماده نمایش نیست. لطفاً چند لحظه دیگر دوباره تلاش کنید."
        else ->
            "خطای ادیوری: $rawMsg"
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

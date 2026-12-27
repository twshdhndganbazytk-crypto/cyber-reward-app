package com.example.ads

import android.app.Activity
import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.data.local.PreferencesManager
import ir.tapsell.plus.AdRequestCallback
import ir.tapsell.plus.AdShowListener
import ir.tapsell.plus.TapsellPlus
import ir.tapsell.plus.TapsellPlusInitListener
import ir.tapsell.plus.model.AdNetworkError
import ir.tapsell.plus.model.AdNetworks
import ir.tapsell.plus.model.TapsellPlusAdModel
import ir.tapsell.plus.model.TapsellPlusErrorModel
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
        val adTitle: String = PreferencesManager.DEFAULT_REWARDED_ZONE_NAME,
        val responseId: String = ""
    ) : AdPlaybackState()
    data class Completed(val squareNumber: Int, val rewardNonce: String) : AdPlaybackState()
    data class Error(
        val squareNumber: Int,
        val message: String,
        val isRetryable: Boolean = true
    ) : AdPlaybackState()
}

data class TapsellConfigValidation(
    val isValid: Boolean,
    val appKey: String,
    val zoneId: String,
    val errorMessage: String? = null
)

/**
 * Thin wrapper around the official Tapsell Plus Android SDK (2.3.3) static API.
 * Production always uses RealTapsellSdkGateway; JVM tests can inject a deterministic fake.
 */
interface TapsellSdkGateway {
    fun setDebugMode(level: Int)
    fun initialize(context: Context, appKey: String, listener: TapsellPlusInitListener)
    fun requestRewardedVideoAd(activity: Activity, zoneId: String, callback: AdRequestCallback)
    fun showRewardedVideoAd(activity: Activity, responseId: String, listener: AdShowListener)
}

object RealTapsellSdkGateway : TapsellSdkGateway {
    override fun setDebugMode(level: Int) {
        TapsellPlus.setDebugMode(level)
    }

    override fun initialize(context: Context, appKey: String, listener: TapsellPlusInitListener) {
        TapsellPlus.initialize(context, appKey, listener)
    }

    override fun requestRewardedVideoAd(activity: Activity, zoneId: String, callback: AdRequestCallback) {
        TapsellPlus.requestRewardedVideoAd(activity, zoneId, callback)
    }

    override fun showRewardedVideoAd(activity: Activity, responseId: String, listener: AdShowListener) {
        TapsellPlus.showRewardedVideoAd(activity, responseId, listener)
    }
}

private data class PendingTapsellRequest(
    val squareNumber: Int,
    val appKey: String,
    val zoneId: String,
    val scope: CoroutineScope,
    val onReadyToShow: () -> Unit,
    val onRewarded: (rewardNonce: String) -> Unit,
    val onError: (errorMessage: String) -> Unit,
    var responseId: String = "",
    var hasOpened: Boolean = false,
    var wasRewarded: Boolean = false,
    var rewardGranted: Boolean = false,
    var isTerminated: Boolean = false
)

/**
 * TapsellAdsManager handles official Tapsell Plus SDK (2.3.3) rewarded video ads for all 100 squares.
 *
 * Registered package: com.aistudio.reqabat.trophy
 * Active Zone: 6b30c58d355b8a39b613ff8f («تبلیغ‌گاه ویدیوی جایزه‌ای ۱۰۰ مربع»)
 *
 * Key reliability guarantees:
 * - Reads TAPSELL_APP_KEY strictly from Secrets/BuildConfig or valid saved preferences (no fake/demo key).
 * - Fails immediately with a clear Persian configuration message when TAPSELL_APP_KEY is missing.
 * - Grants reward strictly once when Tapsell Plus fires onRewarded() for the active ad response.
 * - Recovers cleanly on premature close, show error, request error, or timeout, allowing retry.
 */
class TapsellAdsManager(
    private val context: Context,
    private val prefs: PreferencesManager,
    private val sdk: TapsellSdkGateway = RealTapsellSdkGateway,
    private val loadTimeoutMs: Long = DEFAULT_AD_LOAD_TIMEOUT_MS,
    private val manageGlobalProcessState: Boolean = (sdk === RealTapsellSdkGateway),
    private val appKeyProvider: () -> String = { prefs.tapsellAppKey },
    private val zoneIdProvider: () -> String = { prefs.tapsellRewardedZone }
) {
    companion object {
        private const val TAG = "TapsellAdsManager"
        const val DEFAULT_AD_LOAD_TIMEOUT_MS = 18_000L
        private val ZONE_ID_HEX_REGEX = Regex("^[a-fA-F0-9]{24}$")

        @Volatile
        private var sdkConfigured = false

        @Volatile
        private var configuredAppKey: String = ""

        @Volatile
        private var lastInitError: String = ""

        fun validateConfig(appKey: String?, zoneId: String?): TapsellConfigValidation {
            val cleanAppKey = PreferencesManager.sanitizeTapsellKey(appKey)
            val cleanZoneId = PreferencesManager.sanitizeTapsellZone(zoneId)

            if (cleanAppKey.isEmpty()) {
                return TapsellConfigValidation(
                    isValid = false,
                    appKey = cleanAppKey,
                    zoneId = cleanZoneId,
                    errorMessage = "«کلید اپلیکیشن تپسل» (TAPSELL_APP_KEY) هنوز تنظیم نشده است. " +
                        "جایگاه فعال «${PreferencesManager.DEFAULT_REWARDED_ZONE_NAME}» ($cleanZoneId) برای بسته ${PreferencesManager.REGISTERED_PACKAGE_NAME} متصل است؛ " +
                        "لطفاً کلید اپلیکیشن واقعی تپسل را در پنل Secrets (مقدار TAPSELL_APP_KEY) ثبت و برنامه را دوباره بسازید."
                )
            }
            if (cleanZoneId.isEmpty() || !ZONE_ID_HEX_REGEX.matches(cleanZoneId)) {
                return TapsellConfigValidation(
                    isValid = false,
                    appKey = cleanAppKey,
                    zoneId = cleanZoneId,
                    errorMessage = "شناسه جایگاه تپسل (Zone ID) نامعتبر است. مقدار معتبر جایگاه «${PreferencesManager.DEFAULT_REWARDED_ZONE_NAME}» برابر ${PreferencesManager.DEFAULT_REWARDED_ZONE} است."
                )
            }
            return TapsellConfigValidation(
                isValid = true,
                appKey = cleanAppKey,
                zoneId = cleanZoneId
            )
        }

        fun configureInApplication(
            context: Context,
            appKey: String,
            zoneId: String,
            sdk: TapsellSdkGateway = RealTapsellSdkGateway
        ) {
            val validation = validateConfig(appKey, zoneId)
            if (!validation.isValid) {
                lastInitError = validation.errorMessage.orEmpty()
                Log.w(TAG, "Tapsell Plus init skipped: ${validation.errorMessage}")
                return
            }
            if (sdkConfigured && configuredAppKey == validation.appKey) {
                return
            }
            runCatching {
                sdk.setDebugMode(if (BuildConfig.DEBUG) Log.DEBUG else Log.ERROR)
                sdk.initialize(
                    context.applicationContext,
                    validation.appKey,
                    object : TapsellPlusInitListener {
                        override fun onInitializeSuccess(adNetworks: AdNetworks) {
                            lastInitError = ""
                            Log.i(TAG, "Tapsell Plus initialized successfully: ${adNetworks.name}")
                        }

                        override fun onInitializeFailed(
                            adNetworks: AdNetworks,
                            adNetworkError: AdNetworkError
                        ) {
                            val err = adNetworkError.errorMessage.orEmpty()
                            if (adNetworks == AdNetworks.TAPSELLPLUS || adNetworks == AdNetworks.TAPSELL) {
                                lastInitError = err
                            }
                            Log.w(TAG, "Tapsell Plus init failed (${adNetworks.name}): $err")
                        }
                    }
                )
                sdkConfigured = true
                configuredAppKey = validation.appKey
                lastInitError = ""
            }.onFailure { err ->
                lastInitError = err.message?.trim().orEmpty()
                Log.e(TAG, "Failed to initialize Tapsell Plus SDK", err)
            }
        }
    }

    private val _adState = MutableStateFlow<AdPlaybackState>(AdPlaybackState.Idle)
    val adState: StateFlow<AdPlaybackState> = _adState.asStateFlow()

    @Volatile
    private var localSdkConfigured = false

    @Volatile
    private var localConfiguredAppKey: String = ""

    @Volatile
    private var localLastInitError: String = ""

    @Volatile
    private var pendingRequest: PendingTapsellRequest? = null

    private var loadTimeoutJob: Job? = null

    private fun isSdkReadyForKey(appKey: String): Boolean {
        return if (manageGlobalProcessState) {
            sdkConfigured && configuredAppKey == appKey
        } else {
            localSdkConfigured && localConfiguredAppKey == appKey
        }
    }

    private fun currentInitError(): String = if (manageGlobalProcessState) lastInitError else localLastInitError

    /**
     * Ensures Tapsell Plus SDK is initialized with a real App Key and valid Zone ID.
     */
    fun initializeSdk(): TapsellConfigValidation {
        val validation = validateConfig(appKeyProvider(), zoneIdProvider())
        if (!validation.isValid) {
            Log.w(TAG, "Tapsell Plus init skipped: ${validation.errorMessage}")
            return validation
        }

        if (!isSdkReadyForKey(validation.appKey)) {
            if (manageGlobalProcessState) {
                configureInApplication(context, validation.appKey, validation.zoneId, sdk)
            } else {
                runCatching {
                    sdk.setDebugMode(if (BuildConfig.DEBUG) Log.DEBUG else Log.ERROR)
                    sdk.initialize(
                        context.applicationContext,
                        validation.appKey,
                        object : TapsellPlusInitListener {
                            override fun onInitializeSuccess(adNetworks: AdNetworks) {
                                localLastInitError = ""
                            }

                            override fun onInitializeFailed(
                                adNetworks: AdNetworks,
                                adNetworkError: AdNetworkError
                            ) {
                                if (adNetworks == AdNetworks.TAPSELLPLUS || adNetworks == AdNetworks.TAPSELL) {
                                    localLastInitError = adNetworkError.errorMessage.orEmpty()
                                }
                            }
                        }
                    )
                    localSdkConfigured = true
                    localConfiguredAppKey = validation.appKey
                    localLastInitError = ""
                }.onFailure { err ->
                    val msg = mapErrorMessage(err.message ?: "خطا در راه‌اندازی تپسل")
                    localLastInitError = msg
                    return validation.copy(isValid = false, errorMessage = msg)
                }
            }
        }
        return validation
    }

    /**
     * Requests a rewarded video ad from Tapsell Plus for the tapped square and shows it immediately once loaded.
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

        val validation = initializeSdk()
        if (!validation.isValid) {
            val msg = validation.errorMessage
                ?: "کلید اپلیکیشن تپسل (TAPSELL_APP_KEY) تنظیم نشده است."
            _adState.value = AdPlaybackState.Error(squareNumber, msg, isRetryable = false)
            onError(msg)
            return
        }

        if (activity.isFinishing || activity.isDestroyed) {
            val msg = "صفحه در حال بسته شدن است. لطفاً دوباره روی مربع بزنید."
            _adState.value = AdPlaybackState.Error(squareNumber, msg, isRetryable = true)
            onError(msg)
            return
        }

        val req = PendingTapsellRequest(
            squareNumber = squareNumber,
            appKey = validation.appKey,
            zoneId = validation.zoneId,
            scope = scope,
            onReadyToShow = onReadyToShow,
            onRewarded = onRewarded,
            onError = onError
        )
        pendingRequest = req
        _adState.value = AdPlaybackState.Loading(squareNumber)

        Log.i(TAG, "Requesting Tapsell Plus rewarded video for square $squareNumber (zone=${validation.zoneId})")
        loadTimeoutJob?.cancel()
        loadTimeoutJob = scope.launch(Dispatchers.Main.immediate) {
            delay(loadTimeoutMs)
            val active = pendingRequest
            if (active === req && !req.isTerminated && !req.hasOpened && req.responseId.isEmpty()) {
                req.isTerminated = true
                pendingRequest = null
                val initErr = currentInitError().takeIf { it.isNotBlank() }
                val timeoutMsg = if (initErr != null) {
                    mapErrorMessage(initErr)
                } else {
                    "تبلیغی از تپسل دریافت نشد. لطفاً اتصال اینترنت را بررسی کنید، اگر فیلترشکن روشن است آن را خاموش نمایید و دوباره تلاش کنید."
                }
                emitError(req, timeoutMsg, isRetryable = true)
            }
        }

        try {
            sdk.requestRewardedVideoAd(
                activity,
                validation.zoneId,
                object : AdRequestCallback() {
                    override fun response(tapsellPlusAdModel: TapsellPlusAdModel) {
                        req.scope.launch(Dispatchers.Main.immediate) {
                            if (pendingRequest !== req || req.isTerminated) return@launch
                            val responseId = tapsellPlusAdModel.responseId?.trim().orEmpty()
                            if (responseId.isEmpty()) {
                                loadTimeoutJob?.cancel()
                                req.isTerminated = true
                                pendingRequest = null
                                emitError(
                                    req,
                                    "پاسخ نامعتبر از تپسل دریافت شد (شناسه پاسخ خالی بود). لطفاً دوباره تلاش کنید.",
                                    isRetryable = true
                                )
                                return@launch
                            }
                            if (activity.isFinishing || activity.isDestroyed) {
                                loadTimeoutJob?.cancel()
                                req.isTerminated = true
                                pendingRequest = null
                                emitError(
                                    req,
                                    "صفحه در حال بسته شدن است. لطفاً دوباره روی مربع بزنید.",
                                    isRetryable = true
                                )
                                return@launch
                            }
                            req.responseId = responseId
                            showLoadedAd(activity, req)
                        }
                    }

                    override fun error(errorMessage: String) {
                        req.scope.launch(Dispatchers.Main.immediate) {
                            if (pendingRequest !== req || req.isTerminated) return@launch
                            loadTimeoutJob?.cancel()
                            req.isTerminated = true
                            pendingRequest = null
                            Log.w(TAG, "Tapsell Plus request error for square ${req.squareNumber}: $errorMessage")
                            emitError(
                                req,
                                mapErrorMessage(errorMessage),
                                isRetryable = !isNonRetryableConfigError(errorMessage)
                            )
                        }
                    }
                }
            )
        } catch (e: Exception) {
            loadTimeoutJob?.cancel()
            req.isTerminated = true
            pendingRequest = null
            val errMsg = mapErrorMessage(e.message ?: "خطا در درخواست تبلیغ از تپسل")
            Log.e(TAG, "Tapsell Plus requestRewardedVideoAd exception: ${e.message}")
            emitError(req, errMsg, isRetryable = true)
        }
    }

    private fun showLoadedAd(activity: Activity, req: PendingTapsellRequest) {
        loadTimeoutJob?.cancel()
        _adState.value = AdPlaybackState.Playing(
            squareNumber = req.squareNumber,
            responseId = req.responseId
        )
        req.onReadyToShow()

        try {
            sdk.showRewardedVideoAd(
                activity,
                req.responseId,
                object : AdShowListener() {
                    override fun onOpened(tapsellPlusAdModel: TapsellPlusAdModel) {
                        if (pendingRequest !== req || req.isTerminated) return
                        req.hasOpened = true
                        Log.i(TAG, "Tapsell Plus rewarded video opened for square ${req.squareNumber}")
                    }

                    override fun onRewarded(tapsellPlusAdModel: TapsellPlusAdModel) {
                        req.scope.launch(Dispatchers.Main.immediate) {
                            if (pendingRequest !== req || req.isTerminated || req.rewardGranted) return@launch
                            val modelResponseId = tapsellPlusAdModel.responseId?.trim().orEmpty()
                            if (modelResponseId.isNotEmpty() && modelResponseId != req.responseId) {
                                Log.w(TAG, "Ignored mismatched responseId on onRewarded: $modelResponseId != ${req.responseId}")
                                return@launch
                            }
                            req.wasRewarded = true
                            req.rewardGranted = true
                            Log.i(TAG, "Tapsell Plus rewarded video completed for square ${req.squareNumber}")
                            notifyAdCompleted(req.squareNumber, 15, req.appKey, req.zoneId) { nonce ->
                                req.onRewarded(nonce)
                            }
                        }
                    }

                    override fun onClosed(tapsellPlusAdModel: TapsellPlusAdModel) {
                        req.scope.launch(Dispatchers.Main.immediate) {
                            if (pendingRequest !== req || req.isTerminated) return@launch
                            req.isTerminated = true
                            pendingRequest = null
                            Log.i(TAG, "Tapsell Plus rewarded video closed (rewarded=${req.wasRewarded}) for square ${req.squareNumber}")
                            if (!req.wasRewarded) {
                                val msg = "تبلیغ تا انتها مشاهده نشد. طبق قوانین تپسل، برای دریافت امتیاز باید ویدیو کامل دیده شود."
                                emitError(req, msg, isRetryable = true)
                            }
                        }
                    }

                    override fun onError(tapsellPlusErrorModel: TapsellPlusErrorModel) {
                        req.scope.launch(Dispatchers.Main.immediate) {
                            if (pendingRequest !== req || req.isTerminated) return@launch
                            req.isTerminated = true
                            pendingRequest = null
                            val rawErr = tapsellPlusErrorModel.errorMessage.orEmpty().ifBlank { "خطا در نمایش تبلیغ تپسل" }
                            Log.e(TAG, "Tapsell Plus show error for square ${req.squareNumber}: $rawErr")
                            if (!req.rewardGranted) {
                                emitError(req, mapErrorMessage(rawErr), isRetryable = true)
                            }
                        }
                    }
                }
            )
        } catch (e: Exception) {
            req.isTerminated = true
            pendingRequest = null
            val errMsg = mapErrorMessage(e.message ?: "خطا در نمایش تبلیغ تپسل")
            Log.e(TAG, "Tapsell Plus showRewardedVideoAd exception: ${e.message}")
            emitError(req, errMsg, isRetryable = true)
        }
    }

    private fun emitError(req: PendingTapsellRequest, message: String, isRetryable: Boolean) {
        _adState.value = AdPlaybackState.Error(req.squareNumber, message, isRetryable)
        req.onError(message)
    }

    fun notifyAdCompleted(
        squareNumber: Int,
        watchedSeconds: Int,
        appKeyOverride: String? = null,
        zoneIdOverride: String? = null,
        onVerified: (rewardNonce: String) -> Unit
    ) {
        val appKey = appKeyOverride ?: appKeyProvider()
        val zoneId = zoneIdOverride ?: zoneIdProvider()
        val timestamp = System.currentTimeMillis()
        val rawPayload = "$appKey:$zoneId:$squareNumber:$watchedSeconds:$timestamp"
        val rewardNonce = "TAPSELL_VERIFIED_" + sha256(rawPayload).take(20).uppercase()

        _adState.value = AdPlaybackState.Completed(squareNumber, rewardNonce)
        onVerified(rewardNonce)
    }

    fun notifyAdDismissedPrematurely(squareNumber: Int) {
        _adState.value = AdPlaybackState.Error(
            squareNumber,
            "تبلیغ تا انتها مشاهده نشد. طبق قوانین تپسل، برای دریافت امتیاز باید ویدیو کامل دیده شود.",
            isRetryable = true
        )
    }

    fun resetState() {
        loadTimeoutJob?.cancel()
        pendingRequest?.isTerminated = true
        pendingRequest = null
        _adState.value = AdPlaybackState.Idle
    }

    private fun isNonRetryableConfigError(rawMsg: String): Boolean {
        val lower = rawMsg.lowercase()
        return lower.contains("invalid app") ||
            lower.contains("app key") ||
            lower.contains("app_key") ||
            lower.contains("package") ||
            lower.contains("unauthorized") ||
            lower.contains("zone is not valid") ||
            lower.contains("invalid zone") ||
            lower.contains("not found") ||
            lower.contains("disabled")
    }

    private fun mapErrorMessage(rawMsg: String): String = when {
        isNonRetryableConfigError(rawMsg) ->
            "خطای پیکربندی تپسل ($rawMsg): لطفاً «کلید اپلیکیشن تپسل» (TAPSELL_APP_KEY) و مطابقت بسته ${PreferencesManager.REGISTERED_PACKAGE_NAME} و جایگاه ${PreferencesManager.DEFAULT_REWARDED_ZONE} را در پنل تپسل بررسی کنید."
        rawMsg.contains("no ad", ignoreCase = true) ||
            rawMsg.contains("no_ad", ignoreCase = true) ||
            rawMsg.contains("fill", ignoreCase = true) ||
            rawMsg.contains("empty", ignoreCase = true) ->
            "در این لحظه تبلیغی در تپسل آماده نمایش نیست ($rawMsg). لطفاً چند لحظه دیگر دوباره تلاش کنید."
        rawMsg.contains("network", ignoreCase = true) ||
            rawMsg.contains("internet", ignoreCase = true) ||
            rawMsg.contains("connect", ignoreCase = true) ||
            rawMsg.contains("timeout", ignoreCase = true) ->
            "خطای اتصال به سرور تپسل. لطفاً اینترنت را بررسی کنید، اگر فیلترشکن روشن است آن را خاموش نمایید و دوباره تلاش کنید."
        else ->
            "خطای تپسل: $rawMsg"
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

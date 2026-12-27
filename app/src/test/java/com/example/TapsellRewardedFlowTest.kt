package com.example

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ads.AdPlaybackState
import com.example.ads.TapsellAdsManager
import com.example.ads.TapsellSdkGateway
import com.example.data.local.PreferencesManager
import com.example.model.AdSquare
import com.example.model.SquareStatus
import com.example.ui.screens.SquaresScreen
import com.example.ui.theme.MyApplicationTheme
import ir.tapsell.plus.AdRequestCallback
import ir.tapsell.plus.AdShowListener
import ir.tapsell.plus.TapsellPlusInitListener
import ir.tapsell.plus.model.TapsellPlusAdModel
import ir.tapsell.plus.model.TapsellPlusErrorModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private class FakeTapsellSdkGateway : TapsellSdkGateway {
    var debugLevel: Int? = null
    var initCalls = 0
    var lastAppKey: String? = null
    var lastInitListener: TapsellPlusInitListener? = null

    var requestCalls = 0
    var lastRequestedZoneId: String? = null
    var lastRequestCallback: AdRequestCallback? = null
    var throwOnRequest: RuntimeException? = null

    var showCalls = 0
    var lastShownResponseId: String? = null
    var lastShowListener: AdShowListener? = null
    var throwOnShow: RuntimeException? = null

    override fun setDebugMode(level: Int) {
        debugLevel = level
    }

    override fun initialize(context: Context, appKey: String, listener: TapsellPlusInitListener) {
        initCalls++
        lastAppKey = appKey
        lastInitListener = listener
    }

    override fun requestRewardedVideoAd(
        activity: Activity,
        zoneId: String,
        callback: AdRequestCallback
    ) {
        requestCalls++
        lastRequestedZoneId = zoneId
        lastRequestCallback = callback
        throwOnRequest?.let { throw it }
    }

    override fun showRewardedVideoAd(
        activity: Activity,
        responseId: String,
        listener: AdShowListener
    ) {
        showCalls++
        lastShownResponseId = responseId
        lastShowListener = listener
        throwOnShow?.let { throw it }
    }

    fun emitRequestSuccess(responseId: String, zoneId: String = PreferencesManager.DEFAULT_REWARDED_ZONE) {
        lastRequestCallback?.response(TapsellPlusAdModel(responseId, zoneId))
    }

    fun emitRequestError(message: String) {
        lastRequestCallback?.error(message)
    }

    fun emitOpened(responseId: String, zoneId: String = PreferencesManager.DEFAULT_REWARDED_ZONE) {
        lastShowListener?.onOpened(TapsellPlusAdModel(responseId, zoneId))
    }

    fun emitRewarded(responseId: String, zoneId: String = PreferencesManager.DEFAULT_REWARDED_ZONE) {
        lastShowListener?.onRewarded(TapsellPlusAdModel(responseId, zoneId))
    }

    fun emitClosed(responseId: String, zoneId: String = PreferencesManager.DEFAULT_REWARDED_ZONE) {
        lastShowListener?.onClosed(TapsellPlusAdModel(responseId, zoneId))
    }

    fun emitShowError(
        responseId: String,
        errorMessage: String,
        zoneId: String = PreferencesManager.DEFAULT_REWARDED_ZONE
    ) {
        lastShowListener?.onError(TapsellPlusErrorModel(responseId, zoneId, errorMessage))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestApplication::class)
class TapsellRewardedFlowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var activity: Activity
    private lateinit var prefs: PreferencesManager
    private lateinit var fakeSdk: FakeTapsellSdkGateway
    private val validAppKey = "realtestkeyabcdefghijklmnopqrstuvwxyz0123456789"
    private val activeZoneId = PreferencesManager.DEFAULT_REWARDED_ZONE
    private val publicDemoKey =
        "alsoatsrtrotpqacegkehkaiieckldhrgsbspqtgqnbrrfccrtbdomgjtahflchkqtqosa"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        prefs = PreferencesManager(app)
        prefs.tapsellAppKey = validAppKey
        prefs.tapsellRewardedZone = activeZoneId
        fakeSdk = FakeTapsellSdkGateway()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createManager(
        appKey: String = validAppKey,
        zoneId: String = activeZoneId,
        loadTimeoutMs: Long = TapsellAdsManager.DEFAULT_AD_LOAD_TIMEOUT_MS
    ): TapsellAdsManager {
        return TapsellAdsManager(
            context = app,
            prefs = prefs,
            sdk = fakeSdk,
            loadTimeoutMs = loadTimeoutMs,
            manageGlobalProcessState = false,
            appKeyProvider = { appKey },
            zoneIdProvider = { zoneId }
        )
    }

    @Test
    fun `missing placeholder and demo TAPSELL_APP_KEY fail immediately with clear Persian message and no SDK calls`() {
        val candidates = listOf("", "placeholder", "your_tapsell_app_key_here", publicDemoKey)
        for (candidate in candidates) {
            val manager = createManager(appKey = candidate, zoneId = activeZoneId)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            var rewardedCount = 0
            var errorMessage: String? = null

            manager.requestAndShowRewardedVideo(
                activity = activity,
                squareNumber = 1,
                scope = scope,
                onReadyToShow = {},
                onRewarded = { rewardedCount++ },
                onError = { errorMessage = it }
            )

            val state = manager.adState.value
            assertTrue("Expected Error for candidate len=${candidate.length}", state is AdPlaybackState.Error)
            assertFalse("Config error must not be retryable", (state as AdPlaybackState.Error).isRetryable)
            assertEquals(0, fakeSdk.initCalls)
            assertEquals(0, fakeSdk.requestCalls)
            assertEquals(0, fakeSdk.showCalls)
            assertEquals(0, rewardedCount)
            assertTrue(errorMessage.orEmpty().contains("TAPSELL_APP_KEY"))
            assertTrue(errorMessage.orEmpty().contains(PreferencesManager.REGISTERED_PACKAGE_NAME))
            assertTrue(errorMessage.orEmpty().contains(activeZoneId))
            scope.cancel()
        }
    }

    @Test
    fun `preferences resolve BuildConfig first and fall back to exact active 100-squares zone`() {
        val staleKey = "stale_old_key_should_not_override_buildconfig"
        val staleZone = "000000000000000000000000"
        prefs.tapsellAppKey = staleKey
        prefs.tapsellRewardedZone = staleZone

        val bcKey = PreferencesManager.sanitizeTapsellKey(BuildConfig.TAPSELL_APP_KEY)
            .ifEmpty { PreferencesManager.sanitizeTapsellKey(BuildConfig.TAPSELL_KEY) }
        val bcZone = PreferencesManager.sanitizeTapsellZone(BuildConfig.TAPSELL_REWARDED_ZONE_ID)
            .ifEmpty { PreferencesManager.sanitizeTapsellZone(BuildConfig.TAPSELL_ZONE_ID) }

        if (bcKey.isNotEmpty()) {
            assertEquals(bcKey, prefs.tapsellAppKey)
        } else {
            assertEquals(staleKey, prefs.tapsellAppKey)
        }

        if (bcZone.isNotEmpty()) {
            assertEquals(bcZone, prefs.tapsellRewardedZone)
        } else {
            assertEquals(staleZone, prefs.tapsellRewardedZone)
            prefs.tapsellRewardedZone = ""
            assertEquals("6b30c58d355b8a39b613ff8f", prefs.tapsellRewardedZone)
        }

        assertEquals("com.aistudio.reqabat.trophy", PreferencesManager.REGISTERED_PACKAGE_NAME)
        assertEquals("تبلیغ‌گاه ویدیوی جایزه‌ای ۱۰۰ مربع", PreferencesManager.DEFAULT_REWARDED_ZONE_NAME)
    }

    @Test
    fun `default production manager passes PreferencesManager credentials to SDK initialize and request`() {
        val expectedKey = PreferencesManager.sanitizeTapsellKey(prefs.tapsellAppKey)
        val expectedZone = PreferencesManager.sanitizeTapsellZone(prefs.tapsellRewardedZone)
        val manager = TapsellAdsManager(app, prefs, sdk = fakeSdk, manageGlobalProcessState = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 1,
            scope = scope,
            onReadyToShow = {},
            onRewarded = {},
            onError = {}
        )

        if (expectedKey.isNotEmpty() && expectedZone.isNotEmpty()) {
            assertEquals(1, fakeSdk.initCalls)
            assertEquals(expectedKey, fakeSdk.lastAppKey)
            assertEquals(1, fakeSdk.requestCalls)
            assertEquals(expectedZone, fakeSdk.lastRequestedZoneId)
        } else {
            assertEquals(0, fakeSdk.initCalls)
            assertTrue(manager.adState.value is AdPlaybackState.Error)
        }
        scope.cancel()
    }

    @Test
    fun `invalid zone ID format fails immediately with clear Persian error`() {
        val validation = TapsellAdsManager.validateConfig(validAppKey, "not-a-valid-zone")
        assertFalse(validation.isValid)
        assertTrue(validation.errorMessage.orEmpty().contains("Zone ID"))
        assertTrue(validation.errorMessage.orEmpty().contains(activeZoneId))
    }

    @Test
    fun `full happy path loads shows and grants reward exactly once on real onRewarded`() {
        val manager = createManager()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var readyCount = 0
        val grantedNonces = mutableListOf<String>()
        var errorMsg: String? = null

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 7,
            scope = scope,
            onReadyToShow = { readyCount++ },
            onRewarded = { grantedNonces.add(it) },
            onError = { errorMsg = it }
        )

        assertTrue(manager.adState.value is AdPlaybackState.Loading)
        assertEquals(1, fakeSdk.initCalls)
        assertEquals(validAppKey, fakeSdk.lastAppKey)
        assertEquals(1, fakeSdk.requestCalls)
        assertEquals(activeZoneId, fakeSdk.lastRequestedZoneId)

        fakeSdk.emitRequestSuccess("resp-007")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, fakeSdk.showCalls)
        assertEquals("resp-007", fakeSdk.lastShownResponseId)
        assertEquals(1, readyCount)
        assertTrue(manager.adState.value is AdPlaybackState.Playing)

        // Reward MUST NOT be granted before onRewarded fires
        fakeSdk.emitOpened("resp-007")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(grantedNonces.isEmpty())

        fakeSdk.emitRewarded("resp-007")
        shadowOf(Looper.getMainLooper()).idle()

        // Duplicate onRewarded must NOT grant a second reward
        fakeSdk.emitRewarded("resp-007")
        shadowOf(Looper.getMainLooper()).idle()

        // Subsequent onClosed after real reward must NOT overwrite Completed with Error
        fakeSdk.emitClosed("resp-007")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, grantedNonces.size)
        assertTrue(grantedNonces.first().startsWith("TAPSELL_VERIFIED_"))
        assertEquals(null, errorMsg)
        assertTrue(manager.adState.value is AdPlaybackState.Completed)
        scope.cancel()
    }

    @Test
    fun `premature close grants no reward and allows clean retry`() {
        val manager = createManager()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var rewardCount = 0
        var lastError: String? = null

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 3,
            scope = scope,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = { lastError = it }
        )
        fakeSdk.emitRequestSuccess("resp-003-a")
        shadowOf(Looper.getMainLooper()).idle()
        fakeSdk.emitOpened("resp-003-a")
        fakeSdk.emitClosed("resp-003-a")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, rewardCount)
        assertTrue(manager.adState.value is AdPlaybackState.Error)
        assertTrue((manager.adState.value as AdPlaybackState.Error).isRetryable)
        assertTrue(lastError.orEmpty().contains("انتها"))
        assertTrue(lastError.orEmpty().contains("تپسل"))

        // Retry same square and complete properly
        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 3,
            scope = scope,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = { lastError = it }
        )
        assertTrue(manager.adState.value is AdPlaybackState.Loading)
        fakeSdk.emitRequestSuccess("resp-003-b")
        shadowOf(Looper.getMainLooper()).idle()
        fakeSdk.emitRewarded("resp-003-b")
        fakeSdk.emitClosed("resp-003-b")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, rewardCount)
        assertTrue(manager.adState.value is AdPlaybackState.Completed)
        scope.cancel()
    }

    @Test
    fun `mismatched responseId on onRewarded does not grant reward`() {
        val manager = createManager()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var rewardCount = 0

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 5,
            scope = scope,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = {}
        )
        fakeSdk.emitRequestSuccess("resp-active")
        shadowOf(Looper.getMainLooper()).idle()
        fakeSdk.emitRewarded("resp-different")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, rewardCount)
        assertTrue(manager.adState.value is AdPlaybackState.Playing)
        scope.cancel()
    }

    @Test
    fun `empty responseId and show failure both exit cleanly to retryable Error`() {
        val manager = createManager()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var errorCount = 0
        var rewardCount = 0

        // Empty responseId
        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 10,
            scope = scope,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = { errorCount++ }
        )
        fakeSdk.emitRequestSuccess("   ")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, fakeSdk.showCalls)
        assertTrue(manager.adState.value is AdPlaybackState.Error)
        assertTrue((manager.adState.value as AdPlaybackState.Error).isRetryable)
        assertEquals(1, errorCount)

        // Exception during showRewardedVideoAd
        fakeSdk.throwOnShow = IllegalStateException("Activity error while showing ad")
        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 11,
            scope = scope,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = { errorCount++ }
        )
        fakeSdk.emitRequestSuccess("resp-11")
        shadowOf(Looper.getMainLooper()).idle()

        val stateAfterThrow = manager.adState.value
        assertTrue(stateAfterThrow is AdPlaybackState.Error)
        assertTrue((stateAfterThrow as AdPlaybackState.Error).isRetryable)
        assertEquals(2, errorCount)

        // Async AdShowListener.onError
        fakeSdk.throwOnShow = null
        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 12,
            scope = scope,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = { errorCount++ }
        )
        fakeSdk.emitRequestSuccess("resp-12")
        shadowOf(Looper.getMainLooper()).idle()
        fakeSdk.emitShowError("resp-12", "No ad available")
        shadowOf(Looper.getMainLooper()).idle()

        val stateAfterShowErr = manager.adState.value
        assertTrue(stateAfterShowErr is AdPlaybackState.Error)
        assertTrue((stateAfterShowErr as AdPlaybackState.Error).isRetryable)
        assertEquals(3, errorCount)
        assertEquals(0, rewardCount)
        scope.cancel()
    }

    @Test
    fun `request error marks no-ad retryable and invalid app key non-retryable`() {
        val manager = createManager()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var lastError: String? = null

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 4,
            scope = scope,
            onReadyToShow = {},
            onRewarded = {},
            onError = { lastError = it }
        )
        fakeSdk.emitRequestError("NO AD")
        shadowOf(Looper.getMainLooper()).idle()

        val noAdState = manager.adState.value
        assertTrue(noAdState is AdPlaybackState.Error)
        assertTrue((noAdState as AdPlaybackState.Error).isRetryable)
        assertTrue(lastError.orEmpty().contains("تپسل"))

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 4,
            scope = scope,
            onReadyToShow = {},
            onRewarded = {},
            onError = { lastError = it }
        )
        fakeSdk.emitRequestError("Invalid app key")
        shadowOf(Looper.getMainLooper()).idle()

        val configErrState = manager.adState.value
        assertTrue(configErrState is AdPlaybackState.Error)
        assertFalse((configErrState as AdPlaybackState.Error).isRetryable)
        assertTrue(lastError.orEmpty().contains("TAPSELL_APP_KEY"))
        assertTrue(lastError.orEmpty().contains(activeZoneId))
        scope.cancel()
    }

    @Test
    fun `timeout transitions loading square to retryable error without granting reward`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        val manager = createManager(loadTimeoutMs = 500L)
        var rewardCount = 0
        var errorMessage: String? = null

        manager.requestAndShowRewardedVideo(
            activity = activity,
            squareNumber = 9,
            scope = this,
            onReadyToShow = {},
            onRewarded = { rewardCount++ },
            onError = { errorMessage = it }
        )
        assertTrue(manager.adState.value is AdPlaybackState.Loading)

        testScheduler.advanceTimeBy(600L)
        testScheduler.runCurrent()

        val state = manager.adState.value
        assertTrue(state is AdPlaybackState.Error)
        assertTrue((state as AdPlaybackState.Error).isRetryable)
        assertEquals(0, rewardCount)
        assertTrue(errorMessage.orEmpty().contains("تپسل"))
    }

    @Test
    fun `SquaresScreen retry button triggers retry callback and failed square stays clickable`() {
        var retryClicks = 0
        var squareClicks = 0
        val squares = (1..100).map { num ->
            AdSquare(
                squareNumber = num,
                status = if (num == 2) SquareStatus.FAILED else SquareStatus.READY
            )
        }
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MyApplicationTheme {
                SquaresScreen(
                    squares = squares,
                    cycle = null,
                    errorMessage = "تبلیغی از تپسل دریافت نشد.",
                    canRetryFailedAd = true,
                    onRetryFailedAd = { retryClicks++ },
                    onDismissError = {},
                    onSquareClick = { _, _ -> squareClicks++ }
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithText("تبلیغی از تپسل دریافت نشد.").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_alert_retry_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, retryClicks)

        composeRule.onNodeWithTag("square_item_2").performClick()
        assertEquals(1, squareClicks)
    }
}

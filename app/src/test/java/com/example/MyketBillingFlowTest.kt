package com.example

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.billing.BillingResult
import com.example.billing.MyketBillingManager
import com.example.billing.MyketIabGateway
import com.example.ui.components.FeedbackTone
import com.example.ui.screens.MembershipScreen
import com.example.ui.theme.MyApplicationTheme
import ir.myket.billingclient.IabHelper
import ir.myket.billingclient.util.Inventory
import ir.myket.billingclient.util.Purchase
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeMyketIabGateway : MyketIabGateway {
    var myketInstalled = true
    var setupCalls = 0
    var disposeCalls = 0
    var setupAutoRespond = true
    var setupIsSuccess = true
    var setupResponseCode = IabHelper.BILLING_RESPONSE_RESULT_OK
    var setupMessage = "Setup finished"
    var lastDebugLogging: Boolean? = null

    var launchCalls = 0
    var lastLaunchedSku: String? = null
    var lastDeveloperPayload: String? = null
    var nextPurchaseResult: () -> Triple<Boolean, Int, String> = {
        Triple(true, IabHelper.BILLING_RESPONSE_RESULT_OK, "Success")
    }
    var nextPurchaseObject: Purchase? = null
    var throwOnLaunch: RuntimeException? = null

    var inventoryToReturn: Inventory? = null
    var queryIsSuccess = true

    var consumeCalls = 0
    var lastConsumedPurchase: Purchase? = null
    var consumeIsSuccess = true

    override fun isMyketInstalled(context: Context): Boolean = myketInstalled

    override fun startSetup(
        context: Context,
        publicKey: String,
        debugLogging: Boolean,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String) -> Unit
    ) {
        setupCalls++
        lastDebugLogging = debugLogging
        if (setupAutoRespond) {
            onFinished(setupIsSuccess, setupResponseCode, setupMessage)
        }
    }

    override fun dispose() {
        disposeCalls++
    }

    override fun queryInventoryAsync(
        querySkuDetails: Boolean,
        skus: List<String>,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, inventory: Inventory?) -> Unit
    ) {
        onFinished(
            queryIsSuccess,
            if (queryIsSuccess) IabHelper.BILLING_RESPONSE_RESULT_OK else IabHelper.BILLING_RESPONSE_RESULT_ERROR,
            if (queryIsSuccess) "OK" else "Error",
            inventoryToReturn
        )
    }

    override fun launchPurchaseFlow(
        activity: Activity,
        sku: String,
        developerPayload: String,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, purchase: Purchase?) -> Unit
    ) {
        launchCalls++
        lastLaunchedSku = sku
        lastDeveloperPayload = developerPayload
        throwOnLaunch?.let { throw it }
        val (ok, code, msg) = nextPurchaseResult()
        onFinished(ok, code, msg, nextPurchaseObject)
    }

    override fun consumeAsync(
        purchase: Purchase,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, purchase: Purchase?) -> Unit
    ) {
        consumeCalls++
        lastConsumedPurchase = purchase
        onFinished(
            consumeIsSuccess,
            if (consumeIsSuccess) IabHelper.BILLING_RESPONSE_RESULT_OK else IabHelper.BILLING_RESPONSE_RESULT_ERROR,
            if (consumeIsSuccess) "Consumed" else "Consume failed",
            purchase
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestApplication::class, qualifiers = "w412dp-h1600dp-xxhdpi")
class MyketBillingFlowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var activity: Activity
    private lateinit var fakeGateway: FakeMyketIabGateway
    private lateinit var manager: MyketBillingManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fakeGateway = FakeMyketIabGateway()
        manager = MyketBillingManager(
            context = app,
            gateway = fakeGateway,
            connectTimeoutMs = 200L,
            mainDispatcher = { it() }
        )
    }

    private fun makePurchase(
        sku: String,
        token: String = "tok_${sku}_001",
        orderId: String = "ord_001",
        signature: String = "sig_valid_base64",
        payload: String = "user_42"
    ): Purchase {
        val json = JSONObject().apply {
            put("orderId", orderId)
            put("packageName", MyketBillingManager.REGISTERED_PACKAGE_NAME)
            put("productId", sku)
            put("purchaseTime", 1735280000000L)
            put("purchaseState", 0)
            put("developerPayload", payload)
            put("purchaseToken", token)
            put("token", token)
        }.toString()
        return Purchase(IabHelper.ITEM_TYPE_INAPP, json, signature)
    }

    @Test
    fun `exact active Myket SKUs and package name match panel configuration`() {
        assertEquals("com.aistudio.reqabat.trophy", MyketBillingManager.REGISTERED_PACKAGE_NAME)
        assertEquals("reqabat_upgrade_gold", MyketBillingManager.SKU_UPGRADE_GOLD)
        assertEquals("reqabat_upgrade_silver", MyketBillingManager.SKU_UPGRADE_SILVER)
        assertEquals("reqabat_unlock_100", MyketBillingManager.SKU_SQUARES_100)
        assertEquals("reqabat_unlock_50", MyketBillingManager.SKU_SQUARES_50)
        assertEquals(
            setOf(
                "reqabat_upgrade_gold",
                "reqabat_upgrade_silver",
                "reqabat_unlock_100",
                "reqabat_unlock_50"
            ),
            MyketBillingManager.ALL_SKUS.toSet()
        )
        assertTrue(MyketBillingManager.isConsumableSku("reqabat_unlock_100"))
        assertTrue(MyketBillingManager.isConsumableSku("reqabat_unlock_50"))
        assertFalse(MyketBillingManager.isConsumableSku("reqabat_upgrade_gold"))
        assertFalse(MyketBillingManager.isConsumableSku("reqabat_upgrade_silver"))
        assertTrue(MyketBillingManager.isUpgradeSku("reqabat_upgrade_gold"))
        assertTrue(MyketBillingManager.isUpgradeSku("reqabat_upgrade_silver"))
    }

    @Test
    fun `all four active SKUs launch official Myket purchase flow and return verified purchase payload`() = runTest {
        for (sku in MyketBillingManager.ALL_SKUS) {
            fakeGateway.nextPurchaseObject = makePurchase(sku = sku)
            fakeGateway.nextPurchaseResult = {
                Triple(true, IabHelper.BILLING_RESPONSE_RESULT_OK, "OK")
            }

            val res = manager.launchPurchaseFlow(
                activity = activity,
                sku = sku,
                isReadyInMyket = true,
                developerPayload = "user_42"
            )

            assertTrue("Expected Success for $sku", res is BillingResult.Success)
            val data = (res as BillingResult.Success).data!!
            assertEquals(sku, fakeGateway.lastLaunchedSku)
            assertEquals(sku, data.productId)
            assertEquals("user_42", fakeGateway.lastDeveloperPayload)
            assertEquals("com.aistudio.reqabat.trophy", data.packageName)
            assertTrue(data.purchaseToken.isNotBlank())
            assertTrue(data.rawPurchaseData.isNotBlank())
            assertTrue(data.signature.isNotBlank())
        }
        assertEquals(4, fakeGateway.launchCalls)
    }

    @Test
    fun `user cancellation codes map to Canceled with calm Persian message`() = runTest {
        val cancelCodes = listOf(
            IabHelper.BILLING_RESPONSE_RESULT_USER_CANCELED,
            IabHelper.IABHELPER_USER_CANCELLED
        )
        for (code in cancelCodes) {
            fakeGateway.nextPurchaseObject = null
            fakeGateway.nextPurchaseResult = { Triple(false, code, "User canceled") }

            val res = manager.launchPurchaseFlow(activity, MyketBillingManager.SKU_SQUARES_50)
            assertTrue("Expected Canceled for code $code", res is BillingResult.Canceled)
            val msg = (res as BillingResult.Canceled).message
            assertTrue(msg.contains("لغو"))
            assertTrue(msg.contains("کسر نشده"))
        }
    }

    @Test
    fun `incomplete purchase payload missing signature fails safely as retryable Error`() = runTest {
        fakeGateway.nextPurchaseObject = makePurchase(
            sku = MyketBillingManager.SKU_UPGRADE_GOLD,
            signature = ""
        )
        val res = manager.launchPurchaseFlow(activity, MyketBillingManager.SKU_UPGRADE_GOLD)
        assertTrue(res is BillingResult.Error)
        assertTrue((res as BillingResult.Error).isRetryable)
        assertTrue(res.message.contains("ناقص"))
    }

    @Test
    fun `myket not installed under preparation and unknown SKU are blocked before launching`() = runTest {
        val underPrep = manager.launchPurchaseFlow(
            activity = activity,
            sku = MyketBillingManager.SKU_SQUARES_50,
            isReadyInMyket = false
        )
        assertTrue(underPrep is BillingResult.UnderPreparation)
        assertEquals(0, fakeGateway.launchCalls)

        val badSku = manager.launchPurchaseFlow(
            activity = activity,
            sku = "fake_unknown_sku"
        )
        assertTrue(badSku is BillingResult.Error)
        assertFalse((badSku as BillingResult.Error).isRetryable)
        assertEquals(0, fakeGateway.launchCalls)

        fakeGateway.myketInstalled = false
        val notInstalled = manager.launchPurchaseFlow(
            activity = activity,
            sku = MyketBillingManager.SKU_UPGRADE_SILVER
        )
        assertTrue(notInstalled is BillingResult.MyketNotInstalled)
        assertEquals(0, fakeGateway.launchCalls)
    }

    @Test
    fun `setup timeout and failure reset cleanly so subsequent retry succeeds`() = runTest {
        // First attempt hangs without invoking callback -> must time out and dispose cleanly
        fakeGateway.setupAutoRespond = false
        val timedOut = manager.launchPurchaseFlow(activity, MyketBillingManager.SKU_SQUARES_50)
        assertTrue(timedOut is BillingResult.Error)
        assertTrue((timedOut as BillingResult.Error).isRetryable)
        assertTrue(fakeGateway.disposeCalls >= 1)

        // Second attempt fails setup cleanly
        fakeGateway.setupAutoRespond = true
        fakeGateway.setupIsSuccess = false
        fakeGateway.setupResponseCode = IabHelper.BILLING_RESPONSE_RESULT_BILLING_UNAVAILABLE
        val failed = manager.launchPurchaseFlow(activity, MyketBillingManager.SKU_SQUARES_50)
        assertTrue(failed is BillingResult.Error)
        assertTrue((failed as BillingResult.Error).isRetryable)

        // Third attempt succeeds cleanly
        fakeGateway.setupIsSuccess = true
        fakeGateway.setupResponseCode = IabHelper.BILLING_RESPONSE_RESULT_OK
        fakeGateway.nextPurchaseObject = makePurchase(sku = MyketBillingManager.SKU_SQUARES_50)
        val ok = manager.launchPurchaseFlow(activity, MyketBillingManager.SKU_SQUARES_50)
        assertTrue(ok is BillingResult.Success)
    }

    @Test
    fun `error code mapping produces clear Persian messages and accurate retryability`() {
        val alreadyOwned = MyketBillingManager.mapFailureResult(
            IabHelper.BILLING_RESPONSE_RESULT_ITEM_ALREADY_OWNED,
            "Item already owned"
        )
        assertTrue(alreadyOwned is BillingResult.Error && alreadyOwned.isRetryable)
        assertTrue(MyketBillingManager.isItemAlreadyOwned((alreadyOwned as BillingResult.Error).responseCode))

        val devErr = MyketBillingManager.mapFailureResult(
            IabHelper.BILLING_RESPONSE_RESULT_DEVELOPER_ERROR,
            "Developer error"
        )
        assertTrue(devErr is BillingResult.Error && !devErr.isRetryable)
        assertTrue((devErr as BillingResult.Error).message.contains("com.aistudio.reqabat.trophy"))

        val timeoutErr = MyketBillingManager.mapFailureResult(
            IabHelper.BILLING_RESPONSE_RESULT_TIMEOUT,
            "Timeout"
        )
        assertTrue(timeoutErr is BillingResult.Error && timeoutErr.isRetryable)

        val verifyErr = MyketBillingManager.mapFailureResult(
            IabHelper.IABHELPER_VERIFICATION_FAILED,
            "Signature mismatch"
        )
        assertTrue(verifyErr is BillingResult.Error && verifyErr.isRetryable)
    }

    @Test
    fun `queryPurchases and consumePurchase forward real payload and handle special chars safely`() = runTest {
        val purchase = makePurchase(sku = MyketBillingManager.SKU_SQUARES_100)
        val inv = Inventory().apply { addPurchase(purchase) }
        fakeGateway.inventoryToReturn = inv

        val owned = manager.queryPurchases()
        assertEquals(1, owned.size)
        assertEquals(MyketBillingManager.SKU_SQUARES_100, owned.first().productId)

        val consumedReal = manager.consumePurchase(
            purchaseToken = purchase.token,
            rawPurchaseData = purchase.originalJson,
            signature = purchase.signature
        )
        assertTrue(consumedReal)
        assertEquals(purchase.signature, fakeGateway.lastConsumedPurchase?.signature)

        // Fallback JSON escaping with special characters in token
        val specialToken = "tok_\"with\"_\\slash"
        val consumedSpecial = manager.consumePurchase(purchaseToken = specialToken)
        assertTrue(consumedSpecial)
        assertEquals(specialToken, fakeGateway.lastConsumedPurchase?.token)
    }

    @Test
    fun `handleActivityResult parses valid purchase and ignores canceled intent`() {
        val raw = makePurchase(sku = MyketBillingManager.SKU_UPGRADE_SILVER).originalJson
        val okIntent = Intent().apply {
            putExtra("RESPONSE_CODE", 0)
            putExtra("INAPP_PURCHASE_DATA", raw)
            putExtra("INAPP_DATA_SIGNATURE", "sig_abc")
        }
        val parsed = manager.handleActivityResult(
            MyketBillingManager.REQUEST_CODE_MYKET_PURCHASE,
            Activity.RESULT_OK,
            okIntent
        )
        assertNotNull(parsed)
        assertEquals(MyketBillingManager.SKU_UPGRADE_SILVER, parsed?.productId)
        assertEquals("sig_abc", parsed?.signature)

        val canceled = manager.handleActivityResult(
            MyketBillingManager.REQUEST_CODE_MYKET_PURCHASE,
            Activity.RESULT_CANCELED,
            okIntent
        )
        assertNull(canceled)
    }

    @Test
    fun `MembershipScreen shows Persian cancel alert with 48dp retry button`() {
        var retryClicks = 0
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MyApplicationTheme {
                MembershipScreen(
                    panels = emptyList(),
                    userMembership = null,
                    isLoading = false,
                    cycle = null,
                    errorMessage = "خرید توسط شما لغو شد. هیچ مبلغی کسر نشده است؛ هر زمان مایل بودید می‌توانید دوباره تلاش کنید.",
                    infoMessage = null,
                    onRefresh = {},
                    onDismissMessage = {},
                    onBack = {},
                    userPanelType = "free",
                    userMultiplier = 1,
                    canRetryPurchase = true,
                    purchaseMessageTone = FeedbackTone.INFO,
                    onRetryPurchase = { retryClicks++ }
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithText("خرید توسط شما لغو شد.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("floating_alert_retry_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, retryClicks)
    }
}

package com.example.billing

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.BuildConfig
import ir.myket.billingclient.IabHelper
import ir.myket.billingclient.util.Inventory
import ir.myket.billingclient.util.Purchase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Result of a Myket In-App Billing action.
 */
sealed class BillingResult<out T> {
    data class Success<out T>(val data: T) : BillingResult<T>()
    data class Canceled(
        val message: String,
        val responseCode: Int = IabHelper.BILLING_RESPONSE_RESULT_USER_CANCELED
    ) : BillingResult<Nothing>()
    data class UnderPreparation(val message: String) : BillingResult<Nothing>()
    data class MyketNotInstalled(val message: String) : BillingResult<Nothing>()
    data class Error(
        val message: String,
        val responseCode: Int = -1,
        val isRetryable: Boolean = true
    ) : BillingResult<Nothing>()
}

data class PurchaseData(
    val orderId: String,
    val packageName: String,
    val productId: String,
    val purchaseTime: Long,
    val purchaseToken: String,
    val developerPayload: String = "",
    val rawPurchaseData: String = "",
    val signature: String = ""
)

/**
 * Thin wrapper around the official Myket IAB SDK (ir.myket:billing:2.2).
 * Production always uses RealMyketIabGateway; JVM tests can inject a deterministic fake.
 */
interface MyketIabGateway {
    fun isMyketInstalled(context: Context): Boolean
    fun startSetup(
        context: Context,
        publicKey: String,
        debugLogging: Boolean,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String) -> Unit
    )
    fun dispose()
    fun queryInventoryAsync(
        querySkuDetails: Boolean,
        skus: List<String>,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, inventory: Inventory?) -> Unit
    )
    fun launchPurchaseFlow(
        activity: Activity,
        sku: String,
        developerPayload: String,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, purchase: Purchase?) -> Unit
    )
    fun consumeAsync(
        purchase: Purchase,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, purchase: Purchase?) -> Unit
    )
}

class RealMyketIabGateway : MyketIabGateway {
    private var iabHelper: IabHelper? = null

    override fun isMyketInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo("ir.mservices.market", 0)
            true
        } catch (_: Exception) {
            try {
                context.packageManager.getPackageInfo("com.myket.android", 0)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun startSetup(
        context: Context,
        publicKey: String,
        debugLogging: Boolean,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String) -> Unit
    ) {
        dispose()
        val helper = IabHelper(context.applicationContext, publicKey)
        helper.enableDebugLogging(debugLogging)
        iabHelper = helper
        helper.startSetup { result ->
            onFinished(result.isSuccess, result.response, result.message.orEmpty())
        }
    }

    override fun dispose() {
        val current = iabHelper
        iabHelper = null
        try {
            current?.dispose()
        } catch (_: Exception) {
        }
    }

    override fun queryInventoryAsync(
        querySkuDetails: Boolean,
        skus: List<String>,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, inventory: Inventory?) -> Unit
    ) {
        val helper = iabHelper ?: run {
            onFinished(false, IabHelper.IABHELPER_UNKNOWN_ERROR, "IabHelper is not initialized", null)
            return
        }
        helper.queryInventoryAsync(querySkuDetails, skus) { result, inv ->
            onFinished(result.isSuccess, result.response, result.message.orEmpty(), inv)
        }
    }

    override fun launchPurchaseFlow(
        activity: Activity,
        sku: String,
        developerPayload: String,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, purchase: Purchase?) -> Unit
    ) {
        val helper = iabHelper ?: run {
            onFinished(false, IabHelper.IABHELPER_UNKNOWN_ERROR, "IabHelper is not initialized", null)
            return
        }
        helper.launchPurchaseFlow(
            activity,
            sku,
            { result, purchase ->
                onFinished(result.isSuccess, result.response, result.message.orEmpty(), purchase)
            },
            developerPayload
        )
    }

    override fun consumeAsync(
        purchase: Purchase,
        onFinished: (isSuccess: Boolean, responseCode: Int, message: String, purchase: Purchase?) -> Unit
    ) {
        val helper = iabHelper ?: run {
            onFinished(false, IabHelper.IABHELPER_UNKNOWN_ERROR, "IabHelper is not initialized", null)
            return
        }
        helper.consumeAsync(purchase) { consumedPurchase, result ->
            onFinished(result.isSuccess, result.response, result.message.orEmpty(), consumedPurchase)
        }
    }
}

/**
 * Official Myket Billing SDK v2.2 implementation for package com.aistudio.reqabat.trophy.
 *
 * Active Myket panel SKUs:
 * - Gold upgrade (non-consumable):   reqabat_upgrade_gold
 * - Silver upgrade (non-consumable): reqabat_upgrade_silver
 * - Unlock 100 squares (consumable): reqabat_unlock_100
 * - Unlock 50 squares (consumable):  reqabat_unlock_50
 */
class MyketBillingManager(
    context: Context,
    private val gateway: MyketIabGateway = RealMyketIabGateway(),
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val mainDispatcher: (block: () -> Unit) -> Unit = { block ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Handler(Looper.getMainLooper()).post(block)
        }
    }
) {

    private val appContext: Context = context.applicationContext
    private val purchaseMutex = Mutex()
    private val setupMutex = Mutex()

    @Volatile
    var isBillingReady = false
        private set

    @Volatile
    private var isConnecting = false

    @Volatile
    private var lastSetupError: String = ""

    @Volatile
    private var lastSetupResponseCode: Int = IabHelper.BILLING_RESPONSE_RESULT_OK

    companion object {
        private const val TAG = "MyketBillingManager"
        const val REGISTERED_PACKAGE_NAME = "com.aistudio.reqabat.trophy"
        const val MYKET_PUBLIC_KEY =
            "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCIUMmkIxGVpyKupQajOZqGfhYSkoGA0I1rhDiTLkKCiObtCnqXHJYdTJTRYKlSmA/KIIa4rC08CoZILDRjKKVt+Z3ZOt2pONjTr6jt+FtObbg7bNpTSWbcUE6Np5rz/nV/wHfQvn3wv/AJ9UFW95qAaKpwf0CZLLxG8a33BaB4dwIDAQAB"
        const val REQUEST_CODE_MYKET_PURCHASE = 1001
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000L

        const val SKU_SQUARES_50 = "reqabat_unlock_50"
        const val SKU_SQUARES_100 = "reqabat_unlock_100"
        const val SKU_UPGRADE_SILVER = "reqabat_upgrade_silver"
        const val SKU_UPGRADE_GOLD = "reqabat_upgrade_gold"

        val ALL_SKUS = listOf(
            SKU_UPGRADE_GOLD,
            SKU_UPGRADE_SILVER,
            SKU_SQUARES_100,
            SKU_SQUARES_50
        )

        fun isConsumableSku(sku: String): Boolean =
            sku == SKU_SQUARES_50 || sku == SKU_SQUARES_100

        fun isUpgradeSku(sku: String): Boolean =
            sku == SKU_UPGRADE_SILVER || sku == SKU_UPGRADE_GOLD

        fun isItemAlreadyOwned(responseCode: Int): Boolean =
            responseCode == IabHelper.BILLING_RESPONSE_RESULT_ITEM_ALREADY_OWNED

        fun isUserCanceled(responseCode: Int): Boolean =
            responseCode == IabHelper.BILLING_RESPONSE_RESULT_USER_CANCELED ||
                responseCode == IabHelper.IABHELPER_USER_CANCELLED

        fun mapFailureResult(responseCode: Int, rawMessage: String?): BillingResult<Nothing> {
            val clean = rawMessage?.trim().orEmpty()
            return when {
                isUserCanceled(responseCode) -> BillingResult.Canceled(
                    message = "خرید توسط شما لغو شد. هیچ مبلغی کسر نشده است؛ هر زمان مایل بودید می‌توانید دوباره تلاش کنید.",
                    responseCode = responseCode
                )
                responseCode == IabHelper.BILLING_RESPONSE_RESULT_BILLING_UNAVAILABLE -> BillingResult.Error(
                    message = "سرویس پرداخت مایکت در حال حاضر در دسترس نیست. لطفاً اتصال اینترنت و به‌روز بودن برنامه مایکت را بررسی کنید و دوباره تلاش نمایید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.BILLING_RESPONSE_RESULT_ITEM_UNAVAILABLE -> BillingResult.Error(
                    message = "این محصول در پنل مایکت فعال یا قابل خرید نیست. لطفاً دقایقی دیگر دوباره تلاش کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.BILLING_RESPONSE_RESULT_ITEM_ALREADY_OWNED -> BillingResult.Error(
                    message = "این محصول قبلاً در حساب مایکت شما خریداری شده است. در حال بررسی و بازیابی خرید شما هستیم.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.BILLING_RESPONSE_RESULT_ITEM_NOT_OWNED -> BillingResult.Error(
                    message = "سابقه خرید فعال برای مصرف این محصول در مایکت یافت نشد.",
                    responseCode = responseCode,
                    isRetryable = false
                )
                responseCode == IabHelper.BILLING_RESPONSE_RESULT_DEVELOPER_ERROR -> BillingResult.Error(
                    message = "خطای پیکربندی پرداخت مایکت رخ داد. لطفاً از نصب نسخه رسمی برنامه با شناسه $REGISTERED_PACKAGE_NAME مطمئن شوید.",
                    responseCode = responseCode,
                    isRetryable = false
                )
                responseCode == IabHelper.BILLING_RESPONSE_RESULT_TIMEOUT -> BillingResult.Error(
                    message = "زمان پاسخ‌گویی درگاه مایکت به پایان رسید. لطفاً اتصال اینترنت را بررسی کرده و دوباره تلاش کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.IABHELPER_VERIFICATION_FAILED -> BillingResult.Error(
                    message = "تأیید امضای دیجیتال خرید از سمت مایکت ناموفق بود. لطفاً دوباره تلاش کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.IABHELPER_MISSING_TOKEN -> BillingResult.Error(
                    message = "توکن خرید از مایکت دریافت نشد. لطفاً دوباره تلاش کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.IABHELPER_ASYNC_OPERATION_IN_PROGRESS -> BillingResult.Error(
                    message = "یک عملیات پرداخت دیگر در حال انجام است. لطفاً چند لحظه صبر کرده و دوباره تلاش کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.IABHELPER_IPC_CONNECT_FAILED ||
                    responseCode == IabHelper.IABHELPER_REMOTE_EXCEPTION ||
                    responseCode == IabHelper.IABHELPER_BROADCAST_RECEIVER_CONNECT_FAILED -> BillingResult.Error(
                    message = "ارتباط با برنامه مایکت قطع شد. لطفاً وارد حساب مایکت خود شوید و دوباره تلاش کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                responseCode == IabHelper.IABHELPER_NO_RESULT ||
                    responseCode == IabHelper.IABHELPER_BAD_RESPONSE ||
                    responseCode == IabHelper.IABHELPER_UNKNOWN_PURCHASE_RESPONSE -> BillingResult.Error(
                    message = "پاسخ معتبری از مایکت دریافت نشد. لطفاً وضعیت خرید را با تلاش مجدد بررسی کنید.",
                    responseCode = responseCode,
                    isRetryable = true
                )
                clean.contains("cancel", ignoreCase = true) -> BillingResult.Canceled(
                    message = "خرید توسط شما لغو شد. هیچ مبلغی کسر نشده است؛ هر زمان مایل بودید می‌توانید دوباره تلاش کنید.",
                    responseCode = responseCode
                )
                else -> BillingResult.Error(
                    message = if (clean.isNotEmpty() && clean.any { it in '\u0600'..'\u06FF' }) {
                        clean
                    } else {
                        "پرداخت از طریق مایکت انجام نشد. لطفاً اتصال اینترنت و حساب مایکت خود را بررسی کرده و دوباره تلاش کنید."
                    },
                    responseCode = responseCode,
                    isRetryable = true
                )
            }
        }
    }

    /**
     * Initializes the Myket Billing SDK safely on the main thread.
     */
    fun startConnection() {
        if (isBillingReady || isConnecting) return
        mainDispatcher {
            if (isBillingReady || isConnecting) return@mainDispatcher
            isConnecting = true
            lastSetupError = ""
            Log.d(TAG, "BIND_SERVICE_STARTED: Initializing Myket SDK v2.2 for $REGISTERED_PACKAGE_NAME")

            try {
                gateway.startSetup(
                    context = appContext,
                    publicKey = MYKET_PUBLIC_KEY,
                    debugLogging = BuildConfig.DEBUG
                ) { isSuccess, responseCode, message ->
                    isConnecting = false
                    lastSetupResponseCode = responseCode
                    if (isSuccess) {
                        isBillingReady = true
                        lastSetupError = ""
                        Log.d(TAG, "ON_SERVICE_CONNECTED: Myket Billing Service ready.")
                    } else {
                        isBillingReady = false
                        lastSetupError = message
                        Log.w(TAG, "BIND_SERVICE_FAILED: code=$responseCode msg=$message")
                        gateway.dispose()
                    }
                }
            } catch (e: Exception) {
                isConnecting = false
                isBillingReady = false
                lastSetupResponseCode = IabHelper.IABHELPER_IPC_CONNECT_FAILED
                lastSetupError = e.message.orEmpty()
                Log.e(TAG, "Error starting Myket billing connection", e)
                gateway.dispose()
            }
        }
    }

    /**
     * Safely disposes the Myket IabHelper connection.
     */
    fun endConnection() {
        Log.d(TAG, "ON_SERVICE_DISCONNECTED: Disposing Myket IabHelper.")
        isBillingReady = false
        isConnecting = false
        lastSetupError = ""
        try {
            gateway.dispose()
        } catch (e: Exception) {
            Log.w(TAG, "Error during dispose: ${e.message}")
        }
    }

    /**
     * Checks whether the Myket store app is installed on this device.
     */
    fun isMyketInstalled(): Boolean = gateway.isMyketInstalled(appContext)

    /**
     * Ensures Myket billing service is connected before billing calls.
     * Recovers cleanly if a prior attempt timed out or failed so retries always work.
     */
    private suspend fun ensureConnected(): Boolean = setupMutex.withLock {
        if (isBillingReady) return@withLock true
        startConnection()

        val stepMs = 50L
        val maxWaitSteps = (connectTimeoutMs / stepMs).coerceAtLeast(1L).toInt()
        var waitCount = 0
        while ((isConnecting || !isBillingReady) && waitCount < maxWaitSteps) {
            delay(stepMs)
            waitCount++
            if (isBillingReady) return@withLock true
            if (!isConnecting && !isBillingReady) {
                return@withLock false
            }
        }

        if (!isBillingReady && isConnecting) {
            // Setup hung without invoking listener — reset cleanly so next retry can reconnect.
            Log.w(TAG, "Myket billing setup timed out after ${connectTimeoutMs}ms; resetting connection.")
            endConnection()
            lastSetupResponseCode = IabHelper.BILLING_RESPONSE_RESULT_TIMEOUT
        }
        return@withLock isBillingReady
    }

    /**
     * Queries prices and titles for the 4 active SKUs from Myket.
     */
    suspend fun queryInventory(): Inventory? = withContext(Dispatchers.IO) {
        if (!ensureConnected()) return@withContext null

        suspendCancellableCoroutine { continuation ->
            mainDispatcher {
                try {
                    gateway.queryInventoryAsync(true, ALL_SKUS) { isSuccess, responseCode, message, inv ->
                        if (isSuccess) {
                            Log.d(TAG, "BILLING_SUPPORTED: Inventory queried successfully.")
                            if (continuation.isActive) continuation.resume(inv)
                        } else {
                            Log.w(TAG, "Query inventory failed: code=$responseCode msg=$message")
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Exception during queryInventoryAsync", e)
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
    }

    /**
     * Launches the official Myket purchase flow for one of the 4 active SKUs.
     */
    suspend fun launchPurchaseFlow(
        activity: Activity,
        sku: String,
        isReadyInMyket: Boolean = true,
        requestCode: Int = REQUEST_CODE_MYKET_PURCHASE,
        developerPayload: String = ""
    ): BillingResult<PurchaseData?> = withContext(Dispatchers.IO) {
        purchaseMutex.withLock {
            if (!isReadyInMyket) {
                return@withLock BillingResult.UnderPreparation("این بسته در حال آماده‌سازی در مایکت است.")
            }

            if (sku !in ALL_SKUS) {
                return@withLock BillingResult.Error(
                    message = "شناسه محصول در لیست محصولات فعال مایکت معتبر نیست.",
                    responseCode = IabHelper.BILLING_RESPONSE_RESULT_DEVELOPER_ERROR,
                    isRetryable = false
                )
            }

            if (activity.isFinishing || activity.isDestroyed) {
                return@withLock BillingResult.Error(
                    message = "صفحه پرداخت در حال بسته شدن است. لطفاً دوباره تلاش کنید.",
                    isRetryable = true
                )
            }

            if (!isMyketInstalled()) {
                return@withLock BillingResult.MyketNotInstalled(
                    "برای پرداخت درون‌برنامه‌ای، لطفاً ابتدا برنامه مایکت را نصب و وارد حساب خود شوید."
                )
            }

            if (!ensureConnected()) {
                val mapped = if (lastSetupResponseCode != IabHelper.BILLING_RESPONSE_RESULT_OK) {
                    mapFailureResult(lastSetupResponseCode, lastSetupError)
                } else {
                    BillingResult.Error(
                        message = "امکان برقراری ارتباط با مایکت فراهم نشد. لطفاً وارد حساب مایکت خود شوید و دوباره تلاش کنید.",
                        isRetryable = true
                    )
                }
                return@withLock mapped
            }

            suspendCancellableCoroutine<BillingResult<PurchaseData?>> { continuation ->
                mainDispatcher {
                    Log.d(TAG, "PAYMENT_INTENT_LAUNCHED: Starting Myket purchase flow for $sku")
                    try {
                        gateway.launchPurchaseFlow(activity, sku, developerPayload) { isSuccess, responseCode, message, purchase ->
                            Log.d(TAG, "GET_BUY_INTENT_RESULT: code=$responseCode success=$isSuccess msg=$message")
                            if (isSuccess && purchase != null) {
                                val pData = PurchaseData(
                                    orderId = purchase.orderId.orEmpty(),
                                    packageName = purchase.packageName.orEmpty().ifBlank { REGISTERED_PACKAGE_NAME },
                                    productId = purchase.sku.orEmpty().ifBlank { sku },
                                    purchaseTime = purchase.purchaseTime,
                                    purchaseToken = purchase.token.orEmpty(),
                                    developerPayload = purchase.developerPayload.orEmpty(),
                                    rawPurchaseData = purchase.originalJson.orEmpty(),
                                    signature = purchase.signature.orEmpty()
                                )
                                if (pData.purchaseToken.isBlank() || pData.rawPurchaseData.isBlank() || pData.signature.isBlank()) {
                                    if (continuation.isActive) {
                                        continuation.resume(
                                            BillingResult.Error(
                                                message = "اطلاعات یا امضای خرید از مایکت ناقص دریافت شد. لطفاً دوباره تلاش کنید.",
                                                responseCode = IabHelper.IABHELPER_MISSING_TOKEN,
                                                isRetryable = true
                                            )
                                        )
                                    }
                                } else if (continuation.isActive) {
                                    continuation.resume(BillingResult.Success(pData))
                                }
                            } else {
                                if (continuation.isActive) {
                                    continuation.resume(mapFailureResult(responseCode, message))
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error launching Myket purchase flow", e)
                        val msg = e.message.orEmpty()
                        if (msg.contains("async operation", ignoreCase = true)) {
                            if (continuation.isActive) {
                                continuation.resume(
                                    mapFailureResult(IabHelper.IABHELPER_ASYNC_OPERATION_IN_PROGRESS, msg)
                                )
                            }
                        } else {
                            endConnection()
                            if (continuation.isActive) {
                                continuation.resume(
                                    BillingResult.Error(
                                        message = "خطا در باز کردن صفحه پرداخت مایکت. لطفاً دوباره تلاش کنید.",
                                        isRetryable = true
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Extracts purchase data from the intent (legacy compatibility).
     */
    fun handleActivityResult(requestCode: Int, resultCode: Int, data: Intent?): PurchaseData? {
        var pData: PurchaseData? = null
        if (requestCode == REQUEST_CODE_MYKET_PURCHASE && data != null) {
            val responseCode = data.getIntExtra("RESPONSE_CODE", 0)
            val purchaseData = data.getStringExtra("INAPP_PURCHASE_DATA")
            val dataSignature = data.getStringExtra("INAPP_DATA_SIGNATURE")

            if (resultCode == Activity.RESULT_OK && responseCode == 0 && purchaseData != null) {
                try {
                    val json = JSONObject(purchaseData)
                    pData = PurchaseData(
                        orderId = json.optString("orderId"),
                        packageName = json.optString("packageName"),
                        productId = json.optString("productId"),
                        purchaseTime = json.optLong("purchaseTime"),
                        purchaseToken = json.optString("purchaseToken", json.optString("token")),
                        developerPayload = json.optString("developerPayload"),
                        rawPurchaseData = purchaseData,
                        signature = dataSignature.orEmpty()
                    )
                    Log.d(TAG, "Purchase result parsed successfully: ${pData.productId}")
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing purchase data", e)
                }
            }
        }
        return pData
    }

    /**
     * Queries owned/unconsumed purchases from Myket for safe recovery and restoration.
     */
    suspend fun queryPurchases(): List<PurchaseData> = withContext(Dispatchers.IO) {
        if (!ensureConnected()) return@withContext emptyList()

        suspendCancellableCoroutine { continuation ->
            mainDispatcher {
                try {
                    gateway.queryInventoryAsync(false, ALL_SKUS) { isSuccess, _, _, inv ->
                        if (isSuccess && inv != null) {
                            val list = inv.allPurchases.map { p ->
                                PurchaseData(
                                    orderId = p.orderId.orEmpty(),
                                    packageName = p.packageName.orEmpty().ifBlank { REGISTERED_PACKAGE_NAME },
                                    productId = p.sku.orEmpty(),
                                    purchaseTime = p.purchaseTime,
                                    purchaseToken = p.token.orEmpty(),
                                    developerPayload = p.developerPayload.orEmpty(),
                                    rawPurchaseData = p.originalJson.orEmpty(),
                                    signature = p.signature.orEmpty()
                                )
                            }
                            if (continuation.isActive) continuation.resume(list)
                        } else {
                            if (continuation.isActive) continuation.resume(emptyList())
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Exception during queryPurchases", e)
                    if (continuation.isActive) continuation.resume(emptyList())
                }
            }
        }
    }

    /**
     * Consumes a consumable product (reqabat_unlock_50 / reqabat_unlock_100) after backend verification.
     */
    suspend fun consumePurchase(
        purchaseToken: String,
        rawPurchaseData: String = "",
        signature: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (purchaseToken.isBlank()) return@withContext false
        if (!ensureConnected()) return@withContext false

        try {
            val payloadJson = if (rawPurchaseData.isNotBlank()) {
                rawPurchaseData
            } else {
                JSONObject()
                    .put("purchaseToken", purchaseToken)
                    .put("token", purchaseToken)
                    .toString()
            }
            val purchaseObj = Purchase(IabHelper.ITEM_TYPE_INAPP, payloadJson, signature)
            suspendCancellableCoroutine { continuation ->
                mainDispatcher {
                    try {
                        gateway.consumeAsync(purchaseObj) { isSuccess, responseCode, message, _ ->
                            Log.d(TAG, "Consume result: success=$isSuccess code=$responseCode msg=$message")
                            if (continuation.isActive) continuation.resume(isSuccess)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Exception during consumeAsync dispatch", e)
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception during consumePurchase", e)
            false
        }
    }
}

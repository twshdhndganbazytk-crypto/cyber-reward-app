package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.billing.PaymentMode
import com.example.billing.PaymentModeManager
import com.example.data.local.AppDatabase
import com.example.data.local.PaymentReceiptEntity
import com.example.data.local.PreferencesManager
import com.example.receipt.PaymentReceipt
import com.example.receipt.PaymentReceiptRepository
import com.example.receipt.PersianDateFormatter
import com.example.receipt.ReceiptBitmapRenderer
import com.example.receipt.ReceiptExportFormat
import com.example.receipt.ReceiptStorageAndShare
import com.example.ui.screens.ReceiptDetailModal
import com.example.ui.screens.ReceiptsHistoryScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class, qualifiers = "w412dp-h1600dp-xxhdpi")
class ReceiptAndSandboxTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var receiptRepo: PaymentReceiptRepository
    private lateinit var prefs: PreferencesManager

    private val sampleRealReceipt = PaymentReceipt(
        receiptId = "rcpt_real_001",
        userId = "user_42",
        productId = "pkg_upgrade_gold",
        productTitle = "پنل طلایی",
        productType = "ACCOUNT_UPGRADE",
        amountToman = 120_000L,
        trackingNumber = "GPA.1234-5678-90",
        transactionId = "myket_token_real_abc123",
        description = "خرید تاییدشده پنل طلایی از طریق درگاه رسمی مایکت",
        paymentMethod = PaymentReceipt.PAYMENT_METHOD_MYKET,
        paidAtMs = 1_742_515_200_000L,
        isTest = false,
        multiplierApplied = 6,
        pointsAwarded = 0
    )

    private val legacyTestReceipt = PaymentReceipt(
        receiptId = "test_rcpt_legacy",
        userId = "user_42",
        productId = "sandbox_custom_amount",
        productTitle = "پرداخت آزمایشی",
        productType = "SANDBOX_TEST",
        amountToman = 70_000L,
        trackingNumber = "TEST-TRK-OLD",
        transactionId = "TEST-TXN-OLD",
        description = "legacy test",
        paymentMethod = PaymentReceipt.PAYMENT_METHOD_SANDBOX,
        paidAtMs = 1_742_515_200_000L,
        isTest = true
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferencesManager(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        receiptRepo = PaymentReceiptRepository(db.paymentReceiptDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `persian date formatter converts gregorian to jalali and formats toman accurately`() {
        val (jy, jm, jd) = PersianDateFormatter.gregorianToJalali(2025, 3, 21)
        assertEquals(1404, jy)
        assertEquals(1, jm)
        assertEquals(1, jd)
        assertEquals("۱۴۰۴/۰۱/۰۱", PersianDateFormatter.formatJalaliDate(1_742_515_200_000L))
        val formattedAmount = PersianDateFormatter.formatAmountToman(120_000L)
        assertTrue(formattedAmount.contains("۱۲۰"))
        assertTrue(formattedAmount.endsWith("تومان"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `bitmap renderer creates crisp official receipt PNG frame`() {
        val bmp = ReceiptBitmapRenderer.renderFrame(
            context = context,
            receipt = sampleRealReceipt,
            progress = 1f,
            width = 540,
            height = 780
        )
        assertEquals(540, bmp.width)
        assertEquals(780, bmp.height)
        assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
        assertTrue(bmp.getPixel(270, 390) != 0)
        bmp.recycle()
    }

    @Test
    fun `storage helper supports PNG image only and renders valid PNG file`() {
        assertEquals(listOf(ReceiptExportFormat.PNG), ReceiptExportFormat.entries)
        val fileName = ReceiptStorageAndShare.buildFileName(sampleRealReceipt)
        assertTrue(fileName.startsWith("receipt_"))
        assertTrue(fileName.endsWith(".png"))

        val caption = ReceiptStorageAndShare.buildShareCaption(sampleRealReceipt)
        assertTrue(caption.contains("رقابت کن، جایزه ببر"))
        assertTrue(caption.contains(sampleRealReceipt.trackingNumber))
        assertFalse(caption.contains("آزمایشی"))

        val pngRes = ReceiptStorageAndShare.renderToCacheFile(context, sampleRealReceipt)
        assertTrue("PNG export must succeed", pngRes.isSuccess)
        val pngFile = pngRes.getOrThrow()
        assertTrue(pngFile.exists() && pngFile.length() > 1_000L)
    }

    @Test
    fun `room repository rejects test receipts and purges legacy test rows`() = runTest {
        // Insert a legacy test row directly at DAO level to simulate an upgraded device
        db.paymentReceiptDao().upsertReceipt(PaymentReceiptEntity.fromDomain(legacyTestReceipt))
        // Repository must ignore new test receipts on save
        receiptRepo.saveReceipt(legacyTestReceipt)
        // Repository must persist real receipts
        receiptRepo.saveReceipt(sampleRealReceipt)

        val visible = receiptRepo.getReceiptsForUser("user_42")
        assertEquals(1, visible.size)
        assertEquals(sampleRealReceipt.receiptId, visible.first().receiptId)
        assertNull(receiptRepo.getReceiptById(legacyTestReceipt.receiptId))

        receiptRepo.purgeTestReceipts()
        assertNotNull(receiptRepo.getReceiptByTransactionId(sampleRealReceipt.transactionId))
    }

    @Test
    fun `payment mode manager is strictly locked to official MYKET_MODE`() {
        val manager = PaymentModeManager(prefs)
        assertEquals(PaymentMode.MYKET_MODE, manager.activeMode)
        manager.ensureProductionMode()
        assertEquals(PaymentMode.MYKET_MODE.name, prefs.paymentModeName)
        assertFalse(BuildConfig.ALLOW_SANDBOX_PAYMENT)
    }

    @Test
    fun `receipt detail modal displays official receipt with PNG image save and share only`() {
        var saveClicks = 0
        var shareClicks = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                ReceiptDetailModal(
                    receipt = sampleRealReceipt,
                    isExporting = false,
                    actionMessage = null,
                    actionIsError = false,
                    onDismissActionMessage = {},
                    onSaveImage = { saveClicks++ },
                    onShareImage = { shareClicks++ },
                    onDismiss = {}
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(1200L)

        composeRule.onNodeWithTag("receipt_detail_card").assertIsDisplayed()
        composeRule.onNodeWithText("پرداخت با موفقیت انجام شد").assertIsDisplayed()
        composeRule.onNodeWithTag("receipt_test_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_receipt_save_gif").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_receipt_save_mp4").assertDoesNotExist()

        composeRule.onNodeWithTag("btn_receipt_replay").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_receipt_save_png").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("btn_receipt_share").assertHeightIsAtLeast(48.dp).performClick()

        assertEquals(1, saveClicks)
        assertEquals(1, shareClicks)
    }

    @Test
    fun `receipts history screen hides test rows and displays only real receipts`() {
        composeRule.setContent {
            MyApplicationTheme {
                ReceiptsHistoryScreen(
                    receipts = listOf(sampleRealReceipt, legacyTestReceipt),
                    isExporting = false,
                    actionMessage = null,
                    actionIsError = false,
                    onDismissActionMessage = {},
                    onViewReceipt = {},
                    onSaveReceiptImage = {},
                    onShareReceiptImage = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("رسیدهای پرداخت من").assertIsDisplayed()
        composeRule.onNodeWithTag("receipt_history_card_${sampleRealReceipt.receiptId}").assertIsDisplayed()
        composeRule.onNodeWithTag("receipt_history_card_${legacyTestReceipt.receiptId}").assertDoesNotExist()
        composeRule.onNodeWithTag("filter_receipts_test").assertDoesNotExist()
    }
}

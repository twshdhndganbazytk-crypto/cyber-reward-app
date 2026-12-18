package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.local.PurchaseHistoryEntity
import com.example.data.local.RewardClaimHistoryEntity
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result
import com.example.model.PurchaseHistoryRecord
import com.example.model.RewardClaimRecord
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class OfflineHistoryAndSyncTest {

    private lateinit var context: Context
    private lateinit var prefs: PreferencesManager
    private lateinit var mockWebServer: MockWebServer
    private lateinit var testDbFile: File
    private lateinit var testDb: AppDatabase
    private val recordedPaths = CopyOnWriteArrayList<String>()

    @Volatile
    private var serverMode: String = "ONLINE_PENDING"

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferencesManager(context)
        prefs.clearSession()

        testDbFile = File(context.cacheDir, "offline_history_${System.nanoTime()}.db")
        testDb = Room.databaseBuilder(context, AppDatabase::class.java, testDbFile.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        mockWebServer = MockWebServer()
        recordedPaths.clear()
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                recordedPaths.add(path)
                if (serverMode == "ERROR_503") {
                    return MockResponse().setResponseCode(503).setBody("""{"error":"Temporarily unavailable"}""")
                }

                return when {
                    path.startsWith("/api/health/db") -> MockResponse().setResponseCode(200).setBody(
                        """{"success":true,"status":"connected","backend":"neon-postgresql","tablesCount":26}"""
                    )
                    path.startsWith("/api/store/products") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "success": true,
                          "products": [
                            {
                              "id": "pkg_squares_50",
                              "title": "بسته ۵۰ مربع فوری",
                              "description": "بازگشایی آنی ۵۰ مربع",
                              "productType": "SQUARE_UNLOCK",
                              "unitsGranted": 50,
                              "priceToman": 49000,
                              "myketSku": "reqabat_unlock_50",
                              "badge": "محبوب",
                              "isActive": true,
                              "isReadyInMyket": true,
                              "sortOrder": 1
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/api/store/user-entitlements") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "success": true,
                          "entitlements": {
                            "instantUnlockCredits": 0,
                            "isVip": false,
                            "accountTier": "NORMAL",
                            "multiplier": 1,
                            "totalPurchasedToman": 0
                          }
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/api/store/purchases") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "success": true,
                          "purchases": [
                            {
                              "purchaseId": "PUR_SERVER_001",
                              "userId": "user_offline_1",
                              "productId": "pkg_squares_50",
                              "productTitle": "بسته ۵۰ مربع فوری",
                              "productType": "SQUARE_UNLOCK",
                              "amountToman": 49000,
                              "unitsGranted": 50,
                              "orderId": "MYK-8821",
                              "status": "SUCCESS",
                              "createdAt": "2026-12-10T10:15:30.000Z",
                              "createdAtMs": 1796897730000
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/api/rewards/claims/user/") -> {
                        val claimStatus = if (serverMode == "ONLINE_APPROVED") "APPROVED" else "PENDING"
                        val trackingNo = if (serverMode == "ONLINE_APPROVED") "POST-998877" else ""
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "success": true,
                              "claims": [
                                {
                                  "id": "clm_server_001",
                                  "tracking_code": "CLM-ABCD",
                                  "user_id": "user_offline_1",
                                  "reward_id": "rew_1",
                                  "reward_title": "بسته ۲۰ گیگابایت اینترنت",
                                  "reward_image": "",
                                  "cost_points": 100,
                                  "status": "$claimStatus",
                                  "recipient_name": "سارا رضایی",
                                  "phone": "09123456789",
                                  "shipping_address": "تهران",
                                  "tracking_number": "$trackingNo",
                                  "admin_notes": "",
                                  "created_at": "2026-12-10T11:00:00.000Z"
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/api/rewards/categories") -> MockResponse().setResponseCode(200).setBody("""{"success":true,"categories":[]}""")
                    path.startsWith("/api/rewards/appearance") -> MockResponse().setResponseCode(200).setBody("""{"success":true,"appearance":{"id":"default","hero_title":"هدیه","is_active":true}}""")
                    path.startsWith("/api/rewards") -> MockResponse().setResponseCode(200).setBody("""{"success":true,"rewards":[]}""")
                    else -> MockResponse().setResponseCode(200).setBody(
                        """{"success":true,"competition":{"id":"COMP_1","competitionNumber":1,"title":"مسابقه ۱","status":"ACTIVE"},"userScore":10}"""
                    )
                }
            }
        }
        mockWebServer.start()
        prefs.serverUrl = mockWebServer.url("/").toString()
        prefs.saveUserSession("user_offline_1", "سارا", "رضایی", "09123456789", "tok_test_1", 10)
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun teardown() {
        runCatching { testDb.close() }
        runCatching { testDbFile.delete() }
        runCatching { mockWebServer.shutdown() }
        Dispatchers.resetMain()
    }

    @Test
    fun `migration 1 to 2 preserves existing v1 user data and creates history tables`() = runTest {
        val migFile = File(context.cacheDir, "mig_v1_v2_${System.nanoTime()}.db")
        val rawV1 = SQLiteDatabase.openOrCreateDatabase(migFile, null)
        rawV1.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `users` (
                `id` TEXT NOT NULL,
                `firstName` TEXT NOT NULL,
                `lastName` TEXT NOT NULL,
                `phoneNumber` TEXT NOT NULL,
                `totalScore` INTEGER NOT NULL,
                `token` TEXT NOT NULL,
                `registeredAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        rawV1.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `squares` (
                `squareNumber` INTEGER NOT NULL,
                `status` TEXT NOT NULL,
                `completedAt` INTEGER,
                `cycleId` TEXT NOT NULL,
                PRIMARY KEY(`squareNumber`)
            )
            """.trimIndent()
        )
        rawV1.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `daily_cycles` (
                `cycleId` TEXT NOT NULL,
                `userId` TEXT NOT NULL,
                `startTimeMs` INTEGER NOT NULL,
                `endTimeMs` INTEGER NOT NULL,
                `completedSquares` INTEGER NOT NULL,
                PRIMARY KEY(`cycleId`)
            )
            """.trimIndent()
        )
        rawV1.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `ad_logs` (
                `sessionId` TEXT NOT NULL,
                `userId` TEXT NOT NULL,
                `squareNumber` INTEGER NOT NULL,
                `cycleId` TEXT NOT NULL,
                `timestamp` INTEGER NOT NULL,
                `durationSeconds` INTEGER NOT NULL,
                `status` TEXT NOT NULL,
                `token` TEXT NOT NULL,
                PRIMARY KEY(`sessionId`)
            )
            """.trimIndent()
        )
        rawV1.execSQL(
            "INSERT INTO users (id, firstName, lastName, phoneNumber, totalScore, token, registeredAt) VALUES ('u_mig', 'علی', 'محمدی', '09121112233', 55, 'tok_v1', 1700000000)"
        )
        rawV1.version = 1
        rawV1.close()

        val upgradedDb = Room.databaseBuilder(context, AppDatabase::class.java, migFile.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        val preservedUser = upgradedDb.userDao().getCurrentUser()
        assertNotNull("Existing v1 user must survive MIGRATION_1_2", preservedUser)
        assertEquals("u_mig", preservedUser?.id)
        assertEquals(55, preservedUser?.totalScore)

        upgradedDb.purchaseHistoryDao().upsertPurchase(
            PurchaseHistoryEntity.fromDomain(
                PurchaseHistoryRecord(
                    purchaseId = "PUR_MIG_1",
                    userId = "u_mig",
                    productId = "pkg_squares_50",
                    productTitle = "بسته ۵۰ مربع",
                    productType = "SQUARE_UNLOCK",
                    amountToman = 49000,
                    unitsGranted = 50,
                    orderId = "ORD-1",
                    status = "SUCCESS"
                )
            )
        )
        assertEquals(1, upgradedDb.purchaseHistoryDao().getPurchaseHistory("u_mig").size)

        upgradedDb.close()
        migFile.delete()
    }

    @Test
    fun `persists purchase and claim history across DB restart and reads offline without wiping`() = runTest {
        val repo1 = BackendRepository(context, testDb, prefs)
        val health = repo1.checkDatabaseHealth()
        assertTrue("Neon PG health endpoint should succeed", health.isSuccessful)

        val pRes = repo1.fetchUserPurchaseHistory("user_offline_1")
        assertTrue(pRes is Result.Success)
        assertEquals(1, (pRes as Result.Success).data.size)

        val cRes = repo1.fetchUserClaimsHistory("user_offline_1")
        assertTrue(cRes is Result.Success)
        assertEquals(1, (cRes as Result.Success).data.size)

        // Simulate app restart & offline backend
        testDb.close()
        mockWebServer.shutdown()

        val reopenedDb = Room.databaseBuilder(context, AppDatabase::class.java, testDbFile.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        testDb = reopenedDb
        val repoOffline = BackendRepository(context, reopenedDb, prefs)

        // Network fails -> must return Error, never wipe local Room cache
        val offlinePurchaseSync = repoOffline.fetchUserPurchaseHistory("user_offline_1")
        val offlineClaimSync = repoOffline.fetchUserClaimsHistory("user_offline_1")
        assertTrue(offlinePurchaseSync is Result.Error)
        assertTrue(offlineClaimSync is Result.Error)

        val cachedPurchases = repoOffline.getCachedPurchaseHistory("user_offline_1")
        val cachedClaims = repoOffline.getCachedClaimsHistory("user_offline_1")
        assertEquals(1, cachedPurchases.size)
        assertEquals("PUR_SERVER_001", cachedPurchases[0].purchaseId)
        assertEquals(49000L, cachedPurchases[0].amountToman)

        assertEquals(1, cachedClaims.size)
        assertEquals("clm_server_001", cachedClaims[0].id)
        assertEquals("PENDING", cachedClaims[0].status)
    }

    @Test
    fun `online sync updates claim status without duplicates and rejects local tampering`() = runTest {
        val repo = BackendRepository(context, testDb, prefs)

        // 1. Sync initial server state (PENDING claim, 1 verified purchase)
        assertTrue(repo.fetchUserPurchaseHistory("user_offline_1") is Result.Success)
        assertTrue(repo.fetchUserClaimsHistory("user_offline_1") is Result.Success)

        // 2. Simulate local tampering in Room DB (user alters claim status to APPROVED and injects fake purchase)
        testDb.purchaseHistoryDao().upsertPurchase(
            PurchaseHistoryEntity.fromDomain(
                PurchaseHistoryRecord(
                    purchaseId = "FAKE_TAMPER_PUR_999",
                    userId = "user_offline_1",
                    productId = "pkg_upgrade_gold",
                    productTitle = "ارتقای جعلی",
                    productType = "ACCOUNT_UPGRADE",
                    amountToman = 999999,
                    unitsGranted = 6,
                    orderId = "FAKE-999",
                    status = "SUCCESS"
                )
            )
        )
        testDb.rewardClaimHistoryDao().upsertClaim(
            RewardClaimHistoryEntity.fromDomain(
                RewardClaimRecord(
                    id = "clm_server_001",
                    trackingCode = "CLM-ABCD",
                    userId = "user_offline_1",
                    rewardId = "rew_1",
                    rewardTitle = "بسته ۲۰ گیگابایت اینترنت",
                    costPoints = 100,
                    status = "APPROVED",
                    trackingNumber = "FAKE-POST"
                )
            )
        )

        // 3. Anti-tamper check: local Room rows must NEVER grant credits/VIP/multiplier
        val entRes = repo.fetchUserEntitlements("user_offline_1")
        assertTrue(entRes is Result.Success)
        val entitlements = (entRes as Result.Success).data
        assertEquals(0, entitlements.instantUnlockCredits)
        assertFalse(entitlements.isVip)
        assertEquals("NORMAL", entitlements.accountTier)
        assertEquals(1, entitlements.multiplier)

        // 4. Online sync against server (still PENDING) reconciles and overwrites tampered local data
        assertTrue(repo.fetchUserPurchaseHistory("user_offline_1") is Result.Success)
        assertTrue(repo.fetchUserClaimsHistory("user_offline_1") is Result.Success)

        val cleanPurchases = repo.getCachedPurchaseHistory("user_offline_1")
        assertEquals(1, cleanPurchases.size)
        assertEquals("PUR_SERVER_001", cleanPurchases[0].purchaseId)

        val cleanClaims = repo.getCachedClaimsHistory("user_offline_1")
        assertEquals(1, cleanClaims.size)
        assertEquals("PENDING", cleanClaims[0].status)
        assertEquals("", cleanClaims[0].trackingNumber)

        // 5. Server approves claim with tracking number -> re-sync updates same PK without creating duplicates
        serverMode = "ONLINE_APPROVED"
        assertTrue(repo.fetchUserClaimsHistory("user_offline_1") is Result.Success)
        val approvedClaims = repo.getCachedClaimsHistory("user_offline_1")
        assertEquals(1, approvedClaims.size)
        assertEquals("APPROVED", approvedClaims[0].status)
        assertEquals("POST-998877", approvedClaims[0].trackingNumber)
    }

    @Test
    fun `viewModel preserves cached reward claims when server returns 503`() = runTest {
        val singletonDb = AppDatabase.getInstance(context)
        singletonDb.rewardClaimHistoryDao().replaceForUser(
            "user_offline_1",
            listOf(
                RewardClaimHistoryEntity.fromDomain(
                    RewardClaimRecord(
                        id = "clm_vm_1",
                        trackingCode = "CLM-VM1",
                        userId = "user_offline_1",
                        rewardId = "rew_1",
                        rewardTitle = "هدیه ۲۰ گیگ",
                        costPoints = 100,
                        status = "PENDING"
                    )
                )
            )
        )

        serverMode = "ERROR_503"
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        vm.isTickerEnabled = false

        val deadline = System.currentTimeMillis() + 3000
        while (vm.uiState.value.currentUser == null && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(50)
            ShadowLooper.idleMainLooper()
        }

        vm.loadRewardsData()
        val rewDeadline = System.currentTimeMillis() + 5000
        while ((!vm.uiState.value.isClaimsHistoryOffline || vm.uiState.value.isRewardsLoading) && System.currentTimeMillis() < rewDeadline) {
            kotlinx.coroutines.delay(50)
            ShadowLooper.idleMainLooper()
        }
        assertEquals(1, vm.uiState.value.userClaimsHistory.size)
        assertEquals("clm_vm_1", vm.uiState.value.userClaimsHistory[0].id)
        assertTrue(vm.uiState.value.isClaimsHistoryOffline)
    }

    @Test
    fun `loadRewardsData syncs editable caption text and claims without requesting catalog endpoints`() = runTest {
        serverMode = "ONLINE_PENDING"
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        vm.isTickerEnabled = false

        val initDeadline = System.currentTimeMillis() + 3000
        while (vm.uiState.value.currentUser == null && System.currentTimeMillis() < initDeadline) {
            kotlinx.coroutines.delay(50)
            ShadowLooper.idleMainLooper()
        }

        recordedPaths.clear()
        vm.loadRewardsData()

        val rewDeadline = System.currentTimeMillis() + 5000
        while ((vm.uiState.value.isRewardsLoading || recordedPaths.none { it.startsWith("/api/rewards/claims/user/") }) && System.currentTimeMillis() < rewDeadline) {
            kotlinx.coroutines.delay(50)
            ShadowLooper.idleMainLooper()
        }

        assertTrue(
            "Claims history endpoint should still be synced",
            recordedPaths.any { it.startsWith("/api/rewards/claims/user/user_offline_1") }
        )
        assertTrue(
            "Editable caption text under fixed banner should sync via /api/rewards/appearance",
            recordedPaths.any { it.startsWith("/api/rewards/appearance") }
        )
        assertEquals("هدیه", vm.uiState.value.rewardAppearance.heroTitle)
        assertEquals("هدیه", prefs.cachedRewardCaption)
        assertFalse(
            "Unused /api/rewards/categories endpoint must not be requested",
            recordedPaths.any { it.startsWith("/api/rewards/categories") }
        )
        assertFalse(
            "Unused /api/rewards catalog endpoint must not be requested",
            recordedPaths.any { it == "/api/rewards" || it.startsWith("/api/rewards?") }
        )
        assertNotNull(
            "Bundled fixed gift banner drawable must exist",
            androidx.core.content.ContextCompat.getDrawable(context, R.drawable.banner_gift_fixed)
        )
    }
}

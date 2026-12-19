package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.CycleEntity
import com.example.data.local.PreferencesManager
import com.example.data.local.SquareEntity
import com.example.data.local.UserEntity
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result
import com.example.model.SquareStatus
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class PendingBatchSyncTest {

    private lateinit var context: Context
    private lateinit var prefs: PreferencesManager
    private lateinit var dbFile: File
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var repo: BackendRepository
    private val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val recordedBodies = CopyOnWriteArrayList<String>()

    private val userId = "user_batch_1"
    private val cycleId = "CYC_BATCH_TEST"
    @Volatile
    private var currentServerScore = 0
    @Volatile
    private var serverCompletedSquares: Set<Int> = emptySet()

    @Before
    fun setup() = runTest {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferencesManager(context)
        prefs.clearSession()
        prefs.saveUserSession(userId, "علی", "رضایی", "09120001122", "tok_batch_1", 0)
        prefs.hasCompletedFirstBatchSync = false

        dbFile = File(context.cacheDir, "pending_batch_${System.nanoTime()}.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        val now = System.currentTimeMillis()
        db.userDao().saveUser(
            UserEntity(
                id = userId,
                firstName = "علی",
                lastName = "رضایی",
                phoneNumber = "09120001122",
                totalScore = 0,
                token = "tok_batch_1",
                registeredAt = now
            )
        )
        db.cycleDao().saveCycle(
            CycleEntity(
                cycleId = cycleId,
                userId = userId,
                startTimeMs = now - 60_000L,
                endTimeMs = now + 12 * 3600_000L,
                completedSquares = 0
            )
        )
        val initialSquares = (1..100).map {
            SquareEntity(squareNumber = it, status = SquareStatus.READY.name, completedAt = null, cycleId = cycleId)
        }
        db.squareDao().insertOrUpdateSquares(initialSquares)

        recordedRequests.clear()
        recordedBodies.clear()
        currentServerScore = 0
        serverCompletedSquares = emptySet()

        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val bodyText = request.body.clone().readUtf8()
                recordedRequests.add(request)
                recordedBodies.add(bodyText)
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/api/ads/complete-batch") -> {
                        val reqJson = JSONObject(bodyText)
                        val items = reqJson.getJSONArray("items")
                        val accepted = JSONArray()
                        val skipped = JSONArray()
                        val mutableCompleted = serverCompletedSquares.toMutableSet()
                        var acceptedCount = 0
                        for (i in 0 until items.length()) {
                            val sq = items.getJSONObject(i).getInt("squareNumber")
                            if (mutableCompleted.contains(sq)) {
                                skipped.put(sq)
                            } else {
                                mutableCompleted.add(sq)
                                accepted.put(sq)
                                acceptedCount++
                            }
                        }
                        serverCompletedSquares = mutableCompleted
                        currentServerScore += acceptedCount
                        val resp = JSONObject().apply {
                            put("success", true)
                            put("acceptedSquares", accepted)
                            put("skippedSquares", skipped)
                            put("acceptedCount", acceptedCount)
                            put("awardedPoints", acceptedCount)
                            put("newTotalScore", currentServerScore)
                            put("message", "$acceptedCount مربع با موفقیت ثبت شد.")
                        }
                        MockResponse().setResponseCode(200).setBody(resp.toString())
                    }
                    path.startsWith("/api/squares") -> {
                        val nowMs = System.currentTimeMillis()
                        val sqArr = JSONArray()
                        for (i in 1..100) {
                            sqArr.put(
                                JSONObject().apply {
                                    put("squareNumber", i)
                                    put(
                                        "status",
                                        if (serverCompletedSquares.contains(i)) "COMPLETED" else "READY"
                                    )
                                }
                            )
                        }
                        val resp = JSONObject().apply {
                            put("success", true)
                            put(
                                "cycle",
                                JSONObject().apply {
                                    put("cycleId", cycleId)
                                    put("startTime", nowMs - 60_000L)
                                    put("endTime", nowMs + 12 * 3600_000L)
                                }
                            )
                            put("squares", sqArr)
                        }
                        MockResponse().setResponseCode(200).setBody(resp.toString())
                    }
                    else -> MockResponse().setResponseCode(404).setBody("""{"error":"not found"}""")
                }
            }
        }
        server.start()
        prefs.serverUrl = server.url("/").toString()
        repo = BackendRepository(context, db, prefs)
    }

    @After
    fun teardown() {
        runCatching { db.close() }
        runCatching { dbFile.delete() }
        runCatching { server.shutdown() }
    }

    @Test
    fun `first manual send enforces 5 squares, sends single batch, and subsequent send allows 1`() = runTest {
        // Queue 4 squares locally -> ZERO network requests
        for (sq in 1..4) {
            val res = repo.queueCompletedSquareLocally(userId, sq, "nonce_$sq", 15)
            assertTrue(res is Result.Success)
            assertEquals(sq, (res as Result.Success).data)
        }
        assertEquals(0, recordedRequests.size)
        assertEquals(4, repo.getPendingSyncCount(userId))

        // First manual send with 4 squares must be blocked locally with 422 and zero HTTP calls
        val blocked = repo.submitPendingSquaresBatch(userId, forceIgnoreMinCount = false)
        assertTrue(blocked is Result.Error)
        assertEquals(422, (blocked as Result.Error).code)
        assertEquals(0, recordedRequests.size)
        assertFalse(prefs.hasCompletedFirstBatchSync)

        // Queue 5th square -> still zero HTTP calls
        val fifth = repo.queueCompletedSquareLocally(userId, 5, "nonce_5", 16)
        assertEquals(5, (fifth as Result.Success).data)
        assertEquals(0, recordedRequests.size)

        // Manual send with 5 squares -> EXACTLY ONE batch HTTP call
        val sent = repo.submitPendingSquaresBatch(userId, forceIgnoreMinCount = false)
        assertTrue(sent is Result.Success)
        val batchRes = (sent as Result.Success).data
        assertEquals(5, batchRes.acceptedCount)
        assertEquals(5, batchRes.awardedPoints)
        assertEquals(5, batchRes.newTotalScore)
        assertEquals(1, recordedRequests.size)
        assertTrue(recordedRequests[0].path.orEmpty().startsWith("/api/ads/complete-batch"))
        assertTrue(prefs.hasCompletedFirstBatchSync)
        assertEquals(0, repo.getPendingSyncCount(userId))
        assertEquals(5, prefs.totalScore)
        assertEquals(5, db.userDao().getCurrentUser()?.totalScore)

        // All 5 squares must now be COMPLETED locally
        val localSquaresAfterFirst = repo.getLocalSquares(userId)
        for (sq in 1..5) {
            assertEquals(SquareStatus.COMPLETED, localSquaresAfterFirst.first { it.squareNumber == sq }.status)
        }

        // Subsequent manual send with only 1 square must SUCCEED
        repo.queueCompletedSquareLocally(userId, 6, "nonce_6", 14)
        assertEquals(1, repo.getPendingSyncCount(userId))
        val secondSend = repo.submitPendingSquaresBatch(userId, forceIgnoreMinCount = false)
        assertTrue(secondSend is Result.Success)
        assertEquals(1, (secondSend as Result.Success).data.acceptedCount)
        assertEquals(6, (secondSend as Result.Success).data.newTotalScore)
        assertEquals(2, recordedRequests.size)
        assertEquals(0, repo.getPendingSyncCount(userId))
    }

    @Test
    fun `midnight auto-sync submits fewer than 5 squares even before first manual send`() = runTest {
        assertFalse(prefs.hasCompletedFirstBatchSync)
        repo.queueCompletedSquareLocally(userId, 10, "auto_n1", 12)
        repo.queueCompletedSquareLocally(userId, 11, "auto_n2", 12)
        assertEquals(0, recordedRequests.size)

        val res = repo.submitPendingSquaresBatch(userId, forceIgnoreMinCount = true)
        assertTrue(res is Result.Success)
        assertEquals(2, (res as Result.Success).data.acceptedCount)
        assertEquals(2, (res as Result.Success).data.newTotalScore)
        assertEquals(1, recordedRequests.size)
        assertEquals(0, repo.getPendingSyncCount(userId))
        // Because auto-sync had < 5 squares, the first-time manual gate remains false
        assertFalse(prefs.hasCompletedFirstBatchSync)
    }

    @Test
    fun `getSquares from server preserves local PENDING_SYNC squares when server says READY`() = runTest {
        serverCompletedSquares = setOf(1)
        repo.queueCompletedSquareLocally(userId, 2, "pend_n2", 14)
        repo.queueCompletedSquareLocally(userId, 3, "pend_n3", 14)

        val squares = repo.getSquares(userId)
        assertEquals(SquareStatus.COMPLETED, squares.first { it.squareNumber == 1 }.status)
        assertEquals(SquareStatus.PENDING_SYNC, squares.first { it.squareNumber == 2 }.status)
        assertEquals(SquareStatus.PENDING_SYNC, squares.first { it.squareNumber == 3 }.status)
        assertEquals(SquareStatus.READY, squares.first { it.squareNumber == 4 }.status)
    }

    @Test
    fun `midnight scheduler calculates positive Tehran delays for afternoon and late night`() {
        val tehran = TimeZone.getTimeZone("Asia/Tehran")
        val afternoon = Calendar.getInstance(tehran).apply {
            set(2026, Calendar.DECEMBER, 19, 15, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val afternoonDelay = SquaresSyncScheduler.calculateDelayToNextIranMidnightMs(afternoon)
        // 15:00 -> 23:55 = 8h 55m
        assertEquals(8 * 3600_000L + 55 * 60_000L, afternoonDelay)

        val lateNight = Calendar.getInstance(tehran).apply {
            set(2026, Calendar.DECEMBER, 19, 23, 57, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val lateDelay = SquaresSyncScheduler.calculateDelayToNextIranMidnightMs(lateNight)
        // 23:57 -> 2m 40s (20s before 00:00)
        assertTrue(lateDelay in 60_000L..180_000L)
    }
}

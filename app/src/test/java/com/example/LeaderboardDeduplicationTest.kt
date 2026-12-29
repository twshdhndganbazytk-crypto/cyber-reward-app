package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class LeaderboardDeduplicationTest {

    @Test
    fun `fetchLeaderboard collapses duplicate non-blank userId and keeps distinct highest score`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context)
        prefs.clearSession()

        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "leaderboard": [
                    {"rank": 1, "userId": "u1", "displayName": "علی رضایی", "totalScore": 120, "isCurrentUser": true},
                    {"rank": 2, "userId": "u1", "displayName": "علی رضایی", "totalScore": 80, "isCurrentUser": true},
                    {"rank": 3, "userId": "u2", "displayName": "سارا احمدی", "totalScore": 95, "isCurrentUser": false}
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            prefs.serverUrl = server.url("/").toString()
            val repo = BackendRepository(context, AppDatabase.getInstance(context), prefs)
            val res = repo.fetchLeaderboard("u1")
            assertTrue(res is Result.Success)
            val entries = (res as Result.Success).data
            assertEquals(2, entries.size)
            assertEquals("u1", entries[0].userId)
            assertEquals(120, entries[0].totalScore)
            assertEquals(1, entries[0].rank)
            assertEquals("u2", entries[1].userId)
            assertEquals(95, entries[1].totalScore)
            assertEquals(2, entries[1].rank)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `fetchLeaderboard does not collapse distinct users when server omits userId`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context)
        prefs.clearSession()

        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "leaderboard": [
                    {"rank": 1, "displayName": "علی رضایی", "totalScore": 50, "isCurrentUser": false},
                    {"rank": 2, "displayName": "علی رضایی", "totalScore": 40, "isCurrentUser": true},
                    {"rank": 3, "displayName": "مهدی کریمی", "totalScore": 30, "isCurrentUser": false}
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            prefs.serverUrl = server.url("/").toString()
            val repo = BackendRepository(context, AppDatabase.getInstance(context), prefs)
            val res = repo.fetchLeaderboard("u-current")
            assertTrue(res is Result.Success)
            val entries = (res as Result.Success).data
            assertEquals(3, entries.size)
            assertEquals(listOf(1, 2, 3), entries.map { it.rank })
            assertEquals(listOf(false, true, false), entries.map { it.isCurrentUser })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `loginDirectly normalizes persian digits and country code before sending to server`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context)
        prefs.clearSession()

        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "user": {
                    "id": "u-reinstall-1",
                    "firstName": "مجتبی",
                    "lastName": "کاوری",
                    "phoneNumber": "09351234567",
                    "token": "tok-123",
                    "totalScore": 11
                  }
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            prefs.serverUrl = server.url("/").toString()
            val repo = BackendRepository(context, AppDatabase.getInstance(context), prefs)
            val res = repo.loginDirectly("مجتبی", "کاوری", "+۹۸ ۹۳۵ ۱۲۳ ۴۵۶۷")
            assertTrue(res is Result.Success)
            assertEquals("u-reinstall-1", (res as Result.Success).data.id)
            val recorded = server.takeRequest()
            val sentBody = recorded.body.readUtf8()
            assertTrue("Expected canonical 09351234567 in payload, got: $sentBody", sentBody.contains("\"phoneNumber\":\"09351234567\""))
        } finally {
            server.shutdown()
        }
    }
}

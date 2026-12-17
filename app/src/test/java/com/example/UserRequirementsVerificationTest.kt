package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result
import com.example.viewmodel.AuthUiState
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class UserRequirementsVerificationTest {

    private lateinit var context: Context
    private lateinit var prefs: PreferencesManager
    private lateinit var database: AppDatabase
    private lateinit var repository: BackendRepository
    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferencesManager(context)
        prefs.clearSession()
        database = AppDatabase.getInstance(context)

        mockWebServer = MockWebServer()
        mockWebServer.start()
        prefs.serverUrl = mockWebServer.url("/").toString()

        repository = BackendRepository(context, database, prefs)
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun teardown() {
        mockWebServer.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun `auth state starts without default password and login sends only name, last name, and phone`() = runTest {
        val initialAuth = AuthUiState()
        assertEquals("", initialAuth.firstName)
        assertEquals("", initialAuth.lastName)
        assertEquals("", initialAuth.phoneNumber)
        assertEquals("", initialAuth.password)

        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "success": true,
                      "user": {
                        "id": "usr_3fields_1",
                        "firstName": "سارا",
                        "lastName": "محمدی",
                        "phoneNumber": "09123456789",
                        "totalScore": 0,
                        "token": "SEC_JWT_TEST_TOKEN"
                      }
                    }
                    """.trimIndent()
                )
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"cycle":{"cycleId":"c1","startTime":1000,"endTime":9999999999999},"squares":[]}""")
        )

        val res = repository.loginDirectly("سارا", "محمدی", "09123456789")
        assertTrue(res is Result.Success)

        val recorded = mockWebServer.takeRequest()
        assertEquals("/api/auth/login", recorded.path)
        val bodyJson = JSONObject(recorded.body.readUtf8())
        assertEquals("سارا", bodyJson.getString("firstName"))
        assertEquals("محمدی", bodyJson.getString("lastName"))
        assertEquals("09123456789", bodyJson.getString("phoneNumber"))
        assertFalse(bodyJson.has("password"))
    }

    @Test
    fun `active announcement parses custom colors and marquee setting from server`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "announcement": {
                        "id": "ann_marquee_1",
                        "title": "اطلاعیه",
                        "content": "متن در حال حرکت بالای مربع‌ها",
                        "type": "ANNOUNCEMENT",
                        "isActive": true,
                        "bgColor": "#DC2626",
                        "textColor": "#FFFFFF",
                        "isMarquee": true
                      }
                    }
                    """.trimIndent()
                )
        )

        val res = repository.getActiveAnnouncement()
        assertTrue(res is Result.Success)
        val ann = (res as Result.Success).data
        assertNotNull(ann)
        assertEquals("متن در حال حرکت بالای مربع‌ها", ann!!.content)
        assertEquals("#DC2626", ann.bgColor)
        assertEquals("#FFFFFF", ann.textColor)
        assertTrue(ann.isMarquee)

        val cached = repository.parseCachedAnnouncement()
        assertNotNull(cached)
        assertEquals("#DC2626", cached!!.bgColor)
        assertEquals("#FFFFFF", cached.textColor)
        assertTrue(cached.isMarquee)
    }

    @Test
    fun `fetchRewardAppearance connects strictly to server and returns error on failure instead of fake default`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "success": true,
                      "appearance": {
                        "id": "default",
                        "hero_title": "جایزه آنلاین این هفته: ۵۰ میلیون ریال",
                        "hero_banner_url": "/api/rewards/banners/live.jpg",
                        "is_active": true
                      }
                    }
                    """.trimIndent()
                )
        )

        val okRes = repository.fetchRewardAppearance()
        assertTrue(okRes is Result.Success)
        val config = (okRes as Result.Success).data
        assertEquals("جایزه آنلاین این هفته: ۵۰ میلیون ریال", config.heroTitle)
        assertTrue(config.heroBannerUrl.endsWith("/api/rewards/banners/live.jpg"))

        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("""{"message":"خطای سرور بنر"}"""))
        val errRes = repository.fetchRewardAppearance()
        assertTrue(errRes is Result.Error)
        assertEquals(500, (errRes as Result.Error).code)
    }

    @Test
    fun `fetchLeaderboard connects strictly to server and never fabricates rank 1 fallback on error`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "leaderboard": [
                        { "rank": 1, "userId": "u_top", "displayName": "نفر اول سرور", "totalScore": 450, "isCurrentUser": false },
                        { "rank": 2, "userId": "u_me", "displayName": "شما", "totalScore": 120, "isCurrentUser": true }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val liveRes = repository.fetchLeaderboard("u_me")
        assertTrue(liveRes is Result.Success)
        val rows = (liveRes as Result.Success).data
        assertEquals(2, rows.size)
        assertEquals("نفر اول سرور", rows[0].displayName)
        assertEquals(450, rows[0].totalScore)

        val recorded = mockWebServer.takeRequest()
        assertTrue(recorded.getHeader("Cache-Control")?.contains("no-cache") == true)

        mockWebServer.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"دیتابیس موقتاً در دسترس نیست"}"""))
        val errRes = repository.fetchLeaderboard("u_me")
        assertTrue("Leaderboard must return Result.Error instead of fake rank #1", errRes is Result.Error)
        assertEquals(503, (errRes as Result.Error).code)
    }
}

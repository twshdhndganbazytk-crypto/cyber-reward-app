package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.PreferencesManager
import com.example.ui.screens.SupportScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.AppScreen
import com.example.viewmodel.MainViewModel
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class SupportEmailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `support screen hides email address and opens prefilled mailto chooser on button click`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var backClicked = false

        composeTestRule.setContent {
            MyApplicationTheme {
                SupportScreen(onBackToHome = { backClicked = true })
            }
        }
        composeTestRule.waitForIdle()

        // Email address must NOT be visible anywhere on screen
        composeTestRule.onNode(hasText("twshdhndganbazytk@gmail.com", substring = true)).assertDoesNotExist()
        composeTestRule.onNode(hasText("y08480561@gmail.com", substring = true)).assertDoesNotExist()
        composeTestRule.onNodeWithTag("card_support_email_address").assertDoesNotExist()
        composeTestRule.onNodeWithTag("btn_support_copy_email").assertDoesNotExist()

        composeTestRule.onNodeWithTag("btn_support_send_email").assertIsDisplayed()
        composeTestRule.onNodeWithTag("btn_support_send_email").performClick()
        composeTestRule.waitForIdle()

        val startedChooser = shadowOf(app).nextStartedActivity
        assertNotNull("Expected email chooser intent to be launched", startedChooser)
        assertEquals(Intent.ACTION_CHOOSER, startedChooser.action)

        @Suppress("DEPRECATION")
        val targetIntent = startedChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull("Expected wrapped SENDTO intent inside chooser", targetIntent)
        assertEquals(Intent.ACTION_SENDTO, targetIntent!!.action)

        val uri: Uri? = targetIntent.data
        assertNotNull(uri)
        assertEquals("mailto", uri!!.scheme)
        assertTrue(
            "Expected mailto URI to target twshdhndganbazytk@gmail.com, got: $uri",
            uri.toString().startsWith("mailto:twshdhndganbazytk@gmail.com")
        )

        val recipients = targetIntent.getStringArrayExtra(Intent.EXTRA_EMAIL)
        assertNotNull(recipients)
        assertEquals("twshdhndganbazytk@gmail.com", recipients!![0])

        val subject = targetIntent.getStringExtra(Intent.EXTRA_SUBJECT)
        val body = targetIntent.getStringExtra(Intent.EXTRA_TEXT)
        assertTrue("Expected non-empty pre-filled email subject", !subject.isNullOrBlank())
        assertTrue("Expected non-empty pre-filled email body", !body.isNullOrBlank())
        assertTrue("Expected Persian template greeting in body", body!!.contains("سلام تیم پشتیبانی"))

        composeTestRule.onNodeWithTag("btn_support_back").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun `navigating to support makes zero backend requests`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context)
        prefs.clearSession()

        val mockServer = MockWebServer()
        val recordedPaths = mutableListOf<String>()
        mockServer.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                recordedPaths.add(request.path ?: "")
                return MockResponse().setResponseCode(200).setBody("""{"success":true}""")
            }
        }
        mockServer.start()
        try {
            prefs.serverUrl = mockServer.url("/").toString()
            val viewModel = MainViewModel(ApplicationProvider.getApplicationContext())
            viewModel.isTickerEnabled = false
            recordedPaths.clear()

            viewModel.navigateTo(AppScreen.SUPPORT)
            assertEquals(AppScreen.SUPPORT, viewModel.uiState.value.currentScreen)
            assertTrue(
                "Support navigation must not trigger /api/support or /api/store requests, got: $recordedPaths",
                recordedPaths.none { it.contains("/api/support") || it.contains("/api/store") }
            )
        } finally {
            mockServer.shutdown()
        }
    }
}

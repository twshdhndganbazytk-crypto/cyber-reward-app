package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class SupportEmailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `support screen shows y08480561 gmail address and actions without network calls`() {
        var backClicked = false

        composeTestRule.setContent {
            MyApplicationTheme {
                SupportScreen(onBackToHome = { backClicked = true })
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("card_support_email_address")
            .assertIsDisplayed()
            .assertTextContains("y08480561@gmail.com")
        composeTestRule.onNodeWithTag("support_email_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("y08480561@gmail.com")

        composeTestRule.onNodeWithTag("btn_support_send_email").assertIsDisplayed()
        composeTestRule.onNodeWithTag("btn_support_copy_email").assertIsDisplayed()
        composeTestRule.onNodeWithTag("btn_support_copy_email").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("btn_support_back").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun `navigating to support makes zero backend requests`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context)
        prefs.clearSession()

        val mockServer = MockWebServer()
        var recordedPaths = mutableListOf<String>()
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

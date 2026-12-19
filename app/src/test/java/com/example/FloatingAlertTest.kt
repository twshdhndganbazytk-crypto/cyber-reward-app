package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.ui.components.FeedbackTone
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class FloatingAlertTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `floating alert displays message, countdown, and confirm button with 48dp touch target`() {
        var dismissed = false
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MyApplicationTheme {
                LuxuryFeedbackBanner(
                    message = "برای اولین ارسال حداقل ۵ مربع لازم است.",
                    tone = FeedbackTone.ERROR,
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithTag("floating_alert_overlay").assertIsDisplayed()
        composeRule.onNodeWithText("برای اولین ارسال حداقل ۵ مربع لازم است.").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_alert_countdown").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_alert_confirm_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.mainClock.advanceTimeBy(200L)
        assertTrue(dismissed)
        composeRule.onNodeWithTag("floating_alert_overlay").assertDoesNotExist()
    }

    @Test
    fun `floating alert auto dismisses after 3 seconds`() {
        var dismissCount = 0
        var activeMessage by mutableStateOf<String?>("پیام تست ۳ ثانیه‌ای")
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MyApplicationTheme {
                LuxuryFeedbackBanner(
                    message = activeMessage,
                    tone = FeedbackTone.INFO,
                    onDismiss = {
                        dismissCount++
                        activeMessage = null
                    }
                )
            }
        }

        // Still visible at 1 second
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.onNodeWithTag("floating_alert_overlay").assertIsDisplayed()
        assertEquals(0, dismissCount)

        // Advance past entry animation + 3s countdown
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("floating_alert_overlay").assertDoesNotExist()
    }

    @Test
    fun `floating alert retry button triggers callback`() {
        var retried = false
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MyApplicationTheme {
                LuxuryFeedbackBanner(
                    message = "خطا در ارتباط با سرور",
                    tone = FeedbackTone.ERROR,
                    onRetry = { retried = true },
                    onDismiss = {}
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithTag("floating_alert_retry_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(retried)
    }
}

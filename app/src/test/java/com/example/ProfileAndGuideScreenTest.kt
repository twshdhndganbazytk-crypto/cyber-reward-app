package com.example

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.model.CompetitionInfo
import com.example.model.User
import com.example.ui.screens.AppGuideScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class, qualifiers = "w412dp-h1200dp-xxhdpi")
class ProfileAndGuideScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `profile removes notifications toggle and prize suffix and opens guide screen`() {
        var guideOpened = false
        val user = User(
            id = "u_1",
            firstName = "مجتبی",
            lastName = "چراغ‌زاده",
            phoneNumber = "09339509691",
            totalScore = 8
        )
        val comp = CompetitionInfo(
            id = "COMP_1",
            competitionNumber = 1,
            title = "مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)",
            status = "ACTIVE",
            startedAtMs = 1_700_000_000_000L
        )

        composeRule.setContent {
            MyApplicationTheme {
                ProfileScreen(
                    user = user,
                    activeCompetition = comp,
                    onLogout = {},
                    onNavigateToGuide = { guideOpened = true }
                )
            }
        }
        composeRule.waitForIdle()

        // Both red-marked elements must be removed
        composeRule.onNodeWithText("دریافت اعلان‌ها و یادآورها").assertDoesNotExist()
        composeRule.onNodeWithText("جایزه آیفون و پلی‌استیشن", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("دوره ۱ • مسابقه شماره ۱").assertIsDisplayed()

        // Blue-marked element opens dedicated Guide screen
        composeRule.onNodeWithTag("btn_profile_guide")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(guideOpened)
    }

    @Test
    fun `app guide screen shows all categorized sections and supports back navigation`() {
        var wentBack = false

        composeRule.setContent {
            MyApplicationTheme {
                AppGuideScreen(onBack = { wentBack = true })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("راهنما و قوانین").assertIsDisplayed()
        composeRule.onNodeWithTag("guide_intro_card").assertIsDisplayed()
        listOf(
            "guide_section_intro",
            "guide_section_squares",
            "guide_section_store",
            "guide_section_ranking",
            "guide_section_rules",
            "guide_section_support"
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertExists()
        }

        composeRule.onNodeWithTag("btn_guide_back")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(wentBack)
    }
}

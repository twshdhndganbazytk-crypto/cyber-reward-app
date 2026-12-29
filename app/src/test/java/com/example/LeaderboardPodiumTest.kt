package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import com.example.model.LeaderboardEntry
import com.example.ui.components.ChampionshipPodiumSection
import com.example.ui.theme.MyApplicationTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class, qualifiers = "w412dp-h1600dp-xxhdpi")
class LeaderboardPodiumTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `championship podium displays header, three champions, clear Persian score pills, and titles in RTL`() {
        val topThree = listOf(
            LeaderboardEntry(rank = 1, userId = "u1", displayName = "مجتبی کاوری", totalScore = 11, isCurrentUser = true),
            LeaderboardEntry(rank = 2, userId = "u2", displayName = "مجتبی چراغ زاده", totalScore = 0),
            LeaderboardEntry(rank = 3, userId = "u3", displayName = "علی کاظمی", totalScore = 0)
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    ChampionshipPodiumSection(topThree = topThree)
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(600L)

        composeRule.onNodeWithTag("leaderboard_podium_card").assertIsDisplayed()
        composeRule.onNodeWithTag("leaderboard_podium_rank_1").assertIsDisplayed()
        composeRule.onNodeWithTag("leaderboard_podium_rank_2").assertIsDisplayed()
        composeRule.onNodeWithTag("leaderboard_podium_rank_3").assertIsDisplayed()

        composeRule.onNodeWithText("نفرات برتر دوره").assertIsDisplayed()
        composeRule.onNodeWithText("سکوهای افتخار و برترین امتیازهای این دوره").assertIsDisplayed()

        composeRule.onNodeWithText("مجتبی کاوری").assertIsDisplayed()
        composeRule.onNodeWithText("مجتبی چراغ زاده").assertIsDisplayed()
        composeRule.onNodeWithText("علی کاظمی").assertIsDisplayed()

        composeRule.onNodeWithText("۱۱ امتیاز").assertIsDisplayed()
        composeRule.onAllNodesWithText("۰ امتیاز").assertCountEquals(2)

        composeRule.onNodeWithText("قهرمان • شما").assertIsDisplayed()
        composeRule.onNodeWithText("نایب‌قهرمان").assertIsDisplayed()
        composeRule.onNodeWithText("مقام سوم").assertIsDisplayed()

        // Ensure separated Persian initials do NOT join into unintended words like "مک"
        composeRule.onNode(hasText("مک")).assertDoesNotExist()
        composeRule.onNode(hasText("عک")).assertDoesNotExist()
    }

    @Test
    fun `championship podium marks non-first current user rank title`() {
        val topThree = listOf(
            LeaderboardEntry(rank = 1, userId = "u1", displayName = "رضا محمدی", totalScore = 250),
            LeaderboardEntry(rank = 2, userId = "u2", displayName = "سارا احمدی", totalScore = 180, isCurrentUser = true),
            LeaderboardEntry(rank = 3, userId = "u3", displayName = "امیر حسینی", totalScore = 120)
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    ChampionshipPodiumSection(topThree = topThree)
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(600L)

        composeRule.onNodeWithText("قهرمان").assertIsDisplayed()
        composeRule.onNodeWithText("نایب‌قهرمان • شما").assertIsDisplayed()
        composeRule.onNodeWithText("مقام سوم").assertIsDisplayed()
        composeRule.onNodeWithText("۲۵۰ امتیاز").assertIsDisplayed()
        composeRule.onNodeWithText("۱۸۰ امتیاز").assertIsDisplayed()
        composeRule.onNodeWithText("۱۲۰ امتیاز").assertIsDisplayed()
    }
}

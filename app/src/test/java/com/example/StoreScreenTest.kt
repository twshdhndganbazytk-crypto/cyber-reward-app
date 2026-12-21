package com.example

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.billing.MyketBillingManager
import com.example.model.StoreProduct
import com.example.ui.components.formatTomanPersian
import com.example.ui.screens.MembershipScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class, qualifiers = "w412dp-h1600dp-xxhdpi")
class StoreScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val canonicalProducts = listOf(
        StoreProduct(
            id = "pkg_upgrade_silver",
            title = "پنل نقره‌ای",
            description = "ضریب ۳ برابری امتیاز هر مربع",
            productType = "ACCOUNT_UPGRADE",
            unitsGranted = 3,
            priceToman = 70_000L,
            myketSku = MyketBillingManager.SKU_UPGRADE_SILVER,
            badge = "ضریب ۳X",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 1
        ),
        StoreProduct(
            id = "pkg_upgrade_gold",
            title = "پنل طلایی",
            description = "ضریب ۶ برابری امتیاز هر مربع",
            productType = "ACCOUNT_UPGRADE",
            unitsGranted = 6,
            priceToman = 120_000L,
            myketSku = MyketBillingManager.SKU_UPGRADE_GOLD,
            badge = "ضریب ۶X",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 2
        ),
        StoreProduct(
            id = "pkg_squares_100",
            title = "بازگشایی ۱۰۰ مربع و افزایش امتیاز",
            description = "بازگشایی آنی ۱۰۰ مربع و افزایش امتیاز طبق سطح عضویت",
            productType = "SQUARE_UNLOCK",
            unitsGranted = 100,
            priceToman = 80_000L,
            myketSku = MyketBillingManager.SKU_SQUARES_100,
            badge = "پرفروش",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 3
        ),
        StoreProduct(
            id = "pkg_squares_50",
            title = "بازگشایی ۵۰ مربع",
            description = "بازگشایی آنی ۵۰ مربع و افزایش امتیاز طبق سطح عضویت",
            productType = "SQUARE_UNLOCK",
            unitsGranted = 50,
            priceToman = 45_000L,
            myketSku = MyketBillingManager.SKU_SQUARES_50,
            badge = "به‌صرفه",
            isActive = true,
            isReadyInMyket = true,
            sortOrder = 4
        )
    )

    @Test
    fun `store shows red warning marquee, collapsed drawers by default, and fires purchase callbacks`() {
        val clickedSkus = mutableListOf<String>()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                MembershipScreen(
                    panels = emptyList(),
                    userMembership = null,
                    isLoading = false,
                    cycle = null,
                    errorMessage = null,
                    infoMessage = null,
                    onRefresh = {},
                    onDismissMessage = {},
                    onBack = {},
                    storeProducts = canonicalProducts,
                    userPanelType = "free",
                    userMultiplier = 1,
                    onPurchaseProduct = { clickedSkus.add(it.myketSku) }
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(300L)

        // Renamed from "سطوح عضویت" to "فروشگاه"
        composeRule.onNodeWithText("فروشگاه").assertIsDisplayed()
        composeRule.onNodeWithText("سطوح عضویت").assertDoesNotExist()

        // Red animated warning marquee at the very top
        composeRule.onNodeWithTag("store_warning_marquee_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("store_warning_marquee_text").assertExists()

        // All 4 drawers start collapsed to keep the store uncluttered
        val drawerPairs = listOf(
            "drawer_toggle_silver" to "drawer_content_silver",
            "drawer_toggle_gold" to "drawer_content_gold",
            "drawer_toggle_unlock_100" to "drawer_content_unlock_100",
            "drawer_toggle_unlock_50" to "drawer_content_unlock_50"
        )
        drawerPairs.forEach { (_, contentTag) ->
            composeRule.onNodeWithTag(contentTag).assertDoesNotExist()
        }

        // Expanding and collapsing a drawer works smoothly and meets 48dp touch target
        composeRule.onNodeWithTag("drawer_toggle_silver")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithTag("drawer_content_silver").assertIsDisplayed()

        composeRule.onNodeWithTag("drawer_toggle_silver").performClick()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithTag("drawer_content_silver").assertDoesNotExist()

        // All 4 bold product board cards & custom icons (medals + lightning bolts) visible
        composeRule.onNodeWithTag("store_card_silver").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_silver_medal").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_gold").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_gold_medal").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_unlock_100").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_unlock_100_bolt").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_unlock_50").assertIsDisplayed()
        composeRule.onNodeWithTag("store_card_unlock_50_bolt").assertIsDisplayed()

        // Prices & NORMAL (1X) compact score badges
        composeRule.onAllNodesWithText(com.example.ui.components.formatNumberPersian(70_000L), substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText(com.example.ui.components.formatNumberPersian(120_000L), substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText(com.example.ui.components.formatNumberPersian(80_000L), substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText(com.example.ui.components.formatNumberPersian(45_000L), substring = true).onFirst().assertExists()

        composeRule.onNodeWithText("+۱۰۰ امتیاز").assertIsDisplayed()
        composeRule.onNodeWithText("+۵۰ امتیاز").assertIsDisplayed()

        // Verify >= 48dp touch targets and click callbacks for all 4 Myket buttons
        val tagsAndSkus = listOf(
            "btn_buy_silver" to MyketBillingManager.SKU_UPGRADE_SILVER,
            "btn_buy_gold" to MyketBillingManager.SKU_UPGRADE_GOLD,
            "btn_buy_unlock_100" to MyketBillingManager.SKU_SQUARES_100,
            "btn_buy_unlock_50" to MyketBillingManager.SKU_SQUARES_50
        )
        tagsAndSkus.forEach { (tag, _) ->
            composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        assertEquals(tagsAndSkus.map { it.second }, clickedSkus)
    }

    @Test
    fun `store displays 3X multiplied unlock points for silver tier and expandable breakdown`() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                MembershipScreen(
                    panels = emptyList(),
                    userMembership = null,
                    isLoading = false,
                    cycle = null,
                    errorMessage = null,
                    infoMessage = null,
                    onRefresh = {},
                    onDismissMessage = {},
                    storeProducts = canonicalProducts,
                    userPanelType = "silver",
                    userMultiplier = 3
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(300L)

        composeRule.onNodeWithTag("btn_buy_silver").assertIsNotEnabled()
        composeRule.onNodeWithTag("btn_buy_gold").assertIsEnabled()
        composeRule.onNodeWithText("+۳۰۰ امتیاز").assertIsDisplayed()
        composeRule.onNodeWithText("+۱۵۰ امتیاز").assertIsDisplayed()

        // Open 100-square drawer and check breakdown
        composeRule.onNodeWithTag("drawer_toggle_unlock_100").performClick()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.onNodeWithTag("drawer_content_unlock_100").assertIsDisplayed()
    }

    @Test
    fun `store displays 6X multiplied unlock points for gold tier`() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MyApplicationTheme {
                MembershipScreen(
                    panels = emptyList(),
                    userMembership = null,
                    isLoading = false,
                    cycle = null,
                    errorMessage = null,
                    infoMessage = null,
                    onRefresh = {},
                    onDismissMessage = {},
                    storeProducts = canonicalProducts,
                    userPanelType = "gold",
                    userMultiplier = 6
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(300L)

        composeRule.onNodeWithTag("btn_buy_silver").assertIsNotEnabled()
        composeRule.onNodeWithTag("btn_buy_gold").assertIsNotEnabled()
        composeRule.onNodeWithText("+۶۰۰ امتیاز").assertIsDisplayed()
        composeRule.onNodeWithText("+۳۰۰ امتیاز").assertIsDisplayed()
    }
}

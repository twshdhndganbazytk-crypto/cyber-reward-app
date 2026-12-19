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
import androidx.compose.ui.test.performScrollTo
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
@Config(sdk = [34], application = TestApplication::class)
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
    fun `store shows title, all four Myket items, prices, and fires purchase callbacks`() {
        val clickedSkus = mutableListOf<String>()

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
        composeRule.waitForIdle()

        // Renamed from "سطوح عضویت" to "فروشگاه"
        composeRule.onNodeWithText("فروشگاه").assertIsDisplayed()
        composeRule.onNodeWithText("سطوح عضویت").assertDoesNotExist()

        // Prices & NORMAL (1X) live preview
        composeRule.onAllNodesWithText(formatTomanPersian(70_000L), substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText(formatTomanPersian(120_000L), substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText(formatTomanPersian(80_000L), substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText(formatTomanPersian(45_000L), substring = true).onFirst().assertExists()

        composeRule.onNodeWithText("+۱۰۰ امتیاز").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("+۵۰ امتیاز").performScrollTo().assertIsDisplayed()

        // Verify >= 48dp touch targets and click callbacks for all 4 Myket buttons
        val tagsAndSkus = listOf(
            "btn_buy_silver" to MyketBillingManager.SKU_UPGRADE_SILVER,
            "btn_buy_gold" to MyketBillingManager.SKU_UPGRADE_GOLD,
            "btn_buy_unlock_100" to MyketBillingManager.SKU_SQUARES_100,
            "btn_buy_unlock_50" to MyketBillingManager.SKU_SQUARES_50
        )
        tagsAndSkus.forEach { (tag, _) ->
            composeRule.onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        assertEquals(tagsAndSkus.map { it.second }, clickedSkus)
    }

    @Test
    fun `store displays 3X multiplied unlock points for silver tier`() {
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("btn_buy_silver").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("btn_buy_gold").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithText("+۳۰۰ امتیاز").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("+۱۵۰ امتیاز").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `store displays 6X multiplied unlock points for gold tier`() {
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("btn_buy_silver").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("btn_buy_gold").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("+۶۰۰ امتیاز").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("+۳۰۰ امتیاز").performScrollTo().assertIsDisplayed()
    }
}

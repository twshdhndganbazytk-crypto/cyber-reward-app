package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.billing.MyketBillingManager
import com.example.model.DailyCycle
import com.example.model.StoreProduct
import com.example.ui.components.FeedbackTone
import com.example.ui.components.LuxuryBadge
import com.example.ui.components.LuxuryBadgeTone
import com.example.ui.components.LuxuryCard
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.components.LuxuryHairlineDivider
import com.example.ui.components.LuxuryHighlightCard
import com.example.ui.components.LuxuryLoadingState
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.LuxurySectionHeader
import com.example.ui.components.LuxuryTopBar
import com.example.ui.components.formatTomanPersian
import com.example.ui.components.toPersianDigits
import com.example.ui.theme.*
import org.json.JSONObject

@Composable
fun MembershipScreen(
    panels: List<JSONObject>,
    userMembership: JSONObject?,
    isLoading: Boolean,
    cycle: DailyCycle?,
    errorMessage: String?,
    infoMessage: String?,
    onRefresh: () -> Unit,
    onDismissMessage: () -> Unit,
    onBack: (() -> Unit)? = null,
    storeProducts: List<StoreProduct> = emptyList(),
    purchasingProductId: String? = null,
    userPanelType: String? = null,
    userMultiplier: Int? = null,
    onPurchaseProduct: (StoreProduct) -> Unit = {}
) {
    val rawPanelType = userMembership?.optJSONObject("membership")?.optString("panelType")
        ?: userMembership?.optString("panelType")
        ?: userPanelType
        ?: "free"
    val normalizedTier = when (rawPanelType.lowercase()) {
        "gold", "vip" -> "gold"
        "silver" -> "silver"
        else -> "free"
    }
    val activeMultiplier = userMultiplier
        ?: userMembership?.optJSONObject("membership")?.optInt("multiplier", 0)?.takeIf { it > 0 }
        ?: when (normalizedTier) {
            "gold" -> 6
            "silver" -> 3
            else -> 1
        }
    val activeTierTitle = when (normalizedTier) {
        "gold" -> "طلایی"
        "silver" -> "نقره‌ای"
        else -> "عادی"
    }

    val effectiveProducts = if (storeProducts.isNotEmpty()) storeProducts else defaultStoreProductsForUi()
    val silverProduct = effectiveProducts.firstOrNull {
        it.id == "pkg_upgrade_silver" || it.myketSku == MyketBillingManager.SKU_UPGRADE_SILVER
    } ?: defaultSilverProduct()
    val goldProduct = effectiveProducts.firstOrNull {
        it.id == "pkg_upgrade_gold" || it.myketSku == MyketBillingManager.SKU_UPGRADE_GOLD
    } ?: defaultGoldProduct()
    val unlock100Product = effectiveProducts.firstOrNull {
        it.id == "pkg_squares_100" || it.myketSku == MyketBillingManager.SKU_SQUARES_100
    } ?: defaultUnlock100Product()
    val unlock50Product = effectiveProducts.firstOrNull {
        it.id == "pkg_squares_50" || it.myketSku == MyketBillingManager.SKU_SQUARES_50
    } ?: defaultUnlock50Product()

    BackHandler(enabled = onBack != null) {
        onBack?.invoke()
    }

    LuxuryScreenCanvas {
        Column(modifier = Modifier.fillMaxSize()) {
            LuxuryTopBar(
                title = "فروشگاه",
                subtitle = "خرید مستقیم از درگاه مایکت",
                onBack = onBack,
                backTestTag = "btn_store_back",
                trailingContent = {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "به‌روزرسانی فروشگاه",
                            tint = GoldLight
                        )
                    }
                }
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Active Tier & Live Multiplier Summary Card
                LuxuryCard(
                    borderColor = when (normalizedTier) {
                        "gold" -> GoldAccent
                        "silver" -> SilverAccent
                        else -> CharcoalBorder
                    },
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = when (normalizedTier) {
                                    "gold" -> Icons.Rounded.WorkspacePremium
                                    "silver" -> Icons.Rounded.Verified
                                    else -> Icons.Rounded.Star
                                },
                                contentDescription = null,
                                tint = when (normalizedTier) {
                                    "gold" -> GoldLight
                                    "silver" -> SilverAccent
                                    else -> TextSecondary
                                },
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "سطح فعلی: $activeTierTitle",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = WarmWhite
                                )
                                Text(
                                    text = "هر مربع تبلیغ و خریداری‌شده = ${activeMultiplier.toPersianDigits()} امتیاز",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                        }

                        LuxuryBadge(
                            text = "ضریب ${activeMultiplier.toPersianDigits()}X",
                            tone = when (normalizedTier) {
                                "gold" -> LuxuryBadgeTone.GOLD
                                "silver" -> LuxuryBadgeTone.SILVER
                                else -> LuxuryBadgeTone.NEUTRAL
                            }
                        )
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    LuxuryFeedbackBanner(
                        message = errorMessage,
                        tone = FeedbackTone.ERROR,
                        onDismiss = onDismissMessage
                    )
                } else if (!infoMessage.isNullOrBlank()) {
                    LuxuryFeedbackBanner(
                        message = infoMessage,
                        tone = FeedbackTone.SUCCESS,
                        onDismiss = onDismissMessage
                    )
                }

                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(100.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LuxuryLoadingState(message = "در حال دریافت محصولات فروشگاه…")
                    }
                }

                // Section 1: Membership Panels (Silver & Gold)
                LuxurySectionHeader(
                    title = "پنل‌های عضویت",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                val isSilverActive = normalizedTier == "silver"
                val isGoldActive = normalizedTier == "gold"

                PanelCard(
                    title = silverProduct.title,
                    priceStr = formatTomanPersian(silverProduct.priceToman),
                    multiplierStr = "ضریب ۳ برابری (۳ امتیاز هر مربع)",
                    description = "با خرید پنل نقره‌ای، هم تبلیغ‌ها و هم پکیج‌های بازگشایی ۵۰ و ۱۰۰ مربع با ضریب ۳ محاسبه می‌شوند.",
                    isCurrent = isSilverActive,
                    isDisabled = isSilverActive || isGoldActive || purchasingProductId != null,
                    isPurchasing = purchasingProductId == silverProduct.id,
                    buttonLabel = when {
                        isSilverActive -> "فعال است"
                        isGoldActive -> "سطح طلایی فعال است"
                        else -> "خرید با مایکت • ${formatTomanPersian(silverProduct.priceToman)}"
                    },
                    accentColor = SilverAccent,
                    icon = Icons.Rounded.Verified,
                    isVipGold = false,
                    buttonTestTag = "btn_buy_silver",
                    onBuyClick = { onPurchaseProduct(silverProduct) }
                )

                PanelCard(
                    title = goldProduct.title,
                    priceStr = formatTomanPersian(goldProduct.priceToman),
                    multiplierStr = "ضریب ۶ برابری (۶ امتیاز هر مربع)",
                    description = "بالاترین ضریب امتیاز! هر مربع تبلیغ و هر مربع خریداری‌شده در پکیج‌های ۵۰ و ۱۰۰ مربع برابر با ۶ امتیاز است.",
                    isCurrent = isGoldActive,
                    isDisabled = isGoldActive || purchasingProductId != null,
                    isPurchasing = purchasingProductId == goldProduct.id,
                    buttonLabel = if (isGoldActive) "فعال است" else "خرید با مایکت • ${formatTomanPersian(goldProduct.priceToman)}",
                    accentColor = GoldAccent,
                    icon = Icons.Rounded.WorkspacePremium,
                    isVipGold = true,
                    buttonTestTag = "btn_buy_gold",
                    onBuyClick = { onPurchaseProduct(goldProduct) }
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Section 2: Instant Square Unlock & Score Boost Packages
                LuxurySectionHeader(
                    title = "پکیج‌های بازگشایی مربع و افزایش امتیاز",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                UnlockPackageCard(
                    product = unlock100Product,
                    activeTierTitle = activeTierTitle,
                    activeMultiplier = activeMultiplier,
                    icon = Icons.Rounded.AutoAwesome,
                    isHighlight = true,
                    isPurchasing = purchasingProductId == unlock100Product.id,
                    isDisabled = purchasingProductId != null,
                    buttonTestTag = "btn_buy_unlock_100",
                    onBuyClick = { onPurchaseProduct(unlock100Product) }
                )

                UnlockPackageCard(
                    product = unlock50Product,
                    activeTierTitle = activeTierTitle,
                    activeMultiplier = activeMultiplier,
                    icon = Icons.Rounded.Bolt,
                    isHighlight = false,
                    isPurchasing = purchasingProductId == unlock50Product.id,
                    isDisabled = purchasingProductId != null,
                    buttonTestTag = "btn_buy_unlock_50",
                    onBuyClick = { onPurchaseProduct(unlock50Product) }
                )

                // Myket Security Footer
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = DarkGraySurface.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, CharcoalBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ShoppingBag,
                            contentDescription = null,
                            tint = GoldLight,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "پرداخت امن و تایید آنی از طریق درگاه پرداخت مایکت",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Spacer(modifier = Modifier.height(104.dp))
            }
        }
    }
}

@Composable
fun PanelCard(
    title: String,
    priceStr: String,
    multiplierStr: String,
    description: String,
    isCurrent: Boolean,
    isDisabled: Boolean = isCurrent,
    isPurchasing: Boolean = false,
    buttonLabel: String = "خرید با مایکت",
    accentColor: Color,
    icon: ImageVector = Icons.Rounded.Star,
    isVipGold: Boolean,
    buttonTestTag: String = "btn_buy_panel",
    onBuyClick: () -> Unit = {}
) {
    val borderColor = when {
        isCurrent -> accentColor
        isVipGold -> LuxuryBorderStrong
        else -> CharcoalBorder
    }

    val cardContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isVipGold) GoldLight else accentColor,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isVipGold) GoldLight else WarmWhite
                )
                if (isCurrent) {
                    Spacer(modifier = Modifier.width(8.dp))
                    LuxuryBadge(
                        text = "فعال",
                        icon = Icons.Rounded.CheckCircle,
                        tone = LuxuryBadgeTone.SUCCESS
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            LuxuryBadge(
                text = priceStr,
                tone = when {
                    isVipGold -> LuxuryBadgeTone.GOLD
                    accentColor == SilverAccent -> LuxuryBadgeTone.SILVER
                    else -> LuxuryBadgeTone.NEUTRAL
                }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        LuxuryHairlineDivider(useGoldAccent = isVipGold)
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = multiplierStr,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = WarmWhite
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        Spacer(modifier = Modifier.height(14.dp))

        Button(
            onClick = onBuyClick,
            enabled = !isDisabled && !isPurchasing,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isVipGold) GoldAccent else SilverAccent,
                contentColor = ObsidianBlack,
                disabledContainerColor = DarkGraySurface,
                disabledContentColor = TextSecondary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(buttonTestTag)
        ) {
            if (isPurchasing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = ObsidianBlack
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("در حال اتصال به مایکت…", fontWeight = FontWeight.Bold)
            } else {
                Text(
                    text = buttonLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }

    if (isVipGold) {
        LuxuryHighlightCard(contentPadding = PaddingValues(18.dp)) {
            cardContent()
        }
    } else {
        LuxuryCard(
            borderColor = borderColor,
            contentPadding = PaddingValues(18.dp)
        ) {
            cardContent()
        }
    }
}

@Composable
private fun UnlockPackageCard(
    product: StoreProduct,
    activeTierTitle: String,
    activeMultiplier: Int,
    icon: ImageVector,
    isHighlight: Boolean,
    isPurchasing: Boolean,
    isDisabled: Boolean,
    buttonTestTag: String,
    onBuyClick: () -> Unit
) {
    val units = product.unitsGranted
    val pointsForCurrentTier = units * activeMultiplier
    val silverPts = units * 3
    val goldPts = units * 6

    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isHighlight) GoldLight else SuccessGreen,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = product.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = WarmWhite
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            LuxuryBadge(
                text = formatTomanPersian(product.priceToman),
                tone = if (isHighlight) LuxuryBadgeTone.GOLD else LuxuryBadgeTone.SUCCESS
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Live multiplier calculation box
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ObsidianBlack.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, if (isHighlight) LuxuryBorderStrong else CharcoalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.GridView,
                            contentDescription = null,
                            tint = GoldLight,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "امتیاز با سطح $activeTierTitle (${activeMultiplier.toPersianDigits()}X):",
                            style = MaterialTheme.typography.bodySmall,
                            color = WarmWhite
                        )
                    }
                    Text(
                        text = "+${pointsForCurrentTier.toPersianDigits()} امتیاز",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = GoldLight
                    )
                }
                Text(
                    text = "عادی: +${units.toPersianDigits()} • نقره‌ای: +${silverPts.toPersianDigits()} • طلایی: +${goldPts.toPersianDigits()} امتیاز",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(
                    brush = if (isHighlight) GoldGradientBrush else Brush.horizontalGradient(
                        listOf(SuccessGreen.copy(alpha = 0.85f), GoldAccent.copy(alpha = 0.85f))
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
        ) {
            Button(
                onClick = onBuyClick,
                enabled = !isDisabled && !isPurchasing,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    contentColor = ObsidianBlack,
                    disabledContainerColor = DarkGraySurface.copy(alpha = 0.85f),
                    disabledContentColor = TextSecondary
                ),
                elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(buttonTestTag)
            ) {
                if (isPurchasing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = ObsidianBlack
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("در حال اتصال به مایکت…", fontWeight = FontWeight.Bold)
                } else {
                    Text(
                        text = "خرید با مایکت • ${formatTomanPersian(product.priceToman)}",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold)
                    )
                }
            }
        }
    }

    if (isHighlight) {
        LuxuryHighlightCard(contentPadding = PaddingValues(18.dp)) { content() }
    } else {
        LuxuryCard(borderColor = CharcoalBorder, contentPadding = PaddingValues(18.dp)) { content() }
    }
}

private fun defaultSilverProduct() = StoreProduct(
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
)

private fun defaultGoldProduct() = StoreProduct(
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
)

private fun defaultUnlock100Product() = StoreProduct(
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
)

private fun defaultUnlock50Product() = StoreProduct(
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

private fun defaultStoreProductsForUi(): List<StoreProduct> = listOf(
    defaultSilverProduct(),
    defaultGoldProduct(),
    defaultUnlock100Product(),
    defaultUnlock50Product()
)

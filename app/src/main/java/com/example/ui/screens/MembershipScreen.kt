package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.billing.MyketBillingManager
import com.example.model.DailyCycle
import com.example.model.StoreProduct
import com.example.ui.components.FeedbackTone
import com.example.ui.components.LuxuryBadge
import com.example.ui.components.LuxuryBadgeTone
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.components.LuxuryLoadingState
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.LuxuryTopBar
import com.example.ui.components.formatNumberPersian
import com.example.ui.components.toPersianDigits
import com.example.ui.theme.*
import org.json.JSONObject

/**
 * Cohesive visual identity for Store product boards.
 * Both square-unlock packages intentionally share [EMERALD] so the section reads as one clean family.
 */
enum class StoreBoardStyle {
    SILVER,
    GOLD,
    EMERALD
}

private data class StoreBoardPalette(
    val cardGradient: Brush,
    val borderBrush: Brush,
    val buttonBrush: Brush,
    val accent: Color,
    val titleColor: Color,
    val chipBg: Color,
    val chipBorder: Color,
    val iconBoxBg: Color,
    val glowColor: Color,
    val dividerColor: Color
)

private fun paletteFor(style: StoreBoardStyle): StoreBoardPalette = when (style) {
    StoreBoardStyle.SILVER -> StoreBoardPalette(
        cardGradient = Brush.linearGradient(listOf(StoreSilverTop, StoreSilverBottom)),
        borderBrush = StoreSilverBorderBrush,
        buttonBrush = StoreSilverButtonBrush,
        accent = StoreSilverLight,
        titleColor = WarmWhite,
        chipBg = Color(0xFF334155).copy(alpha = 0.55f),
        chipBorder = Color(0xFFCBD5E1).copy(alpha = 0.45f),
        iconBoxBg = Color(0xFF475569).copy(alpha = 0.42f),
        glowColor = Color(0xFFCBD5E1).copy(alpha = 0.25f),
        dividerColor = Color(0xFFCBD5E1).copy(alpha = 0.20f)
    )
    StoreBoardStyle.GOLD -> StoreBoardPalette(
        cardGradient = Brush.linearGradient(listOf(StoreGoldTop, StoreGoldBottom)),
        borderBrush = StoreGoldBorderBrush,
        buttonBrush = StoreGoldButtonBrush,
        accent = GoldLight,
        titleColor = GoldLight,
        chipBg = GoldAccent.copy(alpha = 0.16f),
        chipBorder = GoldAccent.copy(alpha = 0.55f),
        iconBoxBg = GoldAccent.copy(alpha = 0.20f),
        glowColor = GoldAccent.copy(alpha = 0.30f),
        dividerColor = GoldAccent.copy(alpha = 0.24f)
    )
    StoreBoardStyle.EMERALD -> StoreBoardPalette(
        cardGradient = Brush.linearGradient(listOf(StoreEmeraldTop, StoreEmeraldBottom)),
        borderBrush = StoreEmeraldBorderBrush,
        buttonBrush = StoreEmeraldButtonBrush,
        accent = StoreEmeraldLight,
        titleColor = Color(0xFFECFDF5),
        chipBg = StoreEmeraldAccent.copy(alpha = 0.18f),
        chipBorder = StoreEmeraldLight.copy(alpha = 0.50f),
        iconBoxBg = StoreEmeraldAccent.copy(alpha = 0.22f),
        glowColor = StoreEmeraldAccent.copy(alpha = 0.30f),
        dividerColor = StoreEmeraldLight.copy(alpha = 0.22f)
    )
}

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
    canRetryPurchase: Boolean = false,
    purchaseMessageTone: FeedbackTone? = null,
    onRetryPurchase: () -> Unit = {},
    onPurchaseProduct: (StoreProduct) -> Unit = {},
    onOpenReceipts: (() -> Unit)? = null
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

    var silverExpanded by remember { mutableStateOf(false) }
    var goldExpanded by remember { mutableStateOf(false) }
    var unlock100Expanded by remember { mutableStateOf(false) }
    var unlock50Expanded by remember { mutableStateOf(false) }

    BackHandler(enabled = onBack != null) {
        onBack?.invoke()
    }

    LuxuryScreenCanvas {
        Column(modifier = Modifier.fillMaxSize()) {
            LuxuryTopBar(
                title = "فروشگاه",
                subtitle = "درگاه پرداخت مایکت",
                onBack = onBack,
                backTestTag = "btn_store_back",
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onOpenReceipts != null) {
                            IconButton(
                                onClick = onOpenReceipts,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("btn_store_receipts")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ReceiptLong,
                                    contentDescription = "رسیدهای پرداخت من",
                                    tint = GoldLight
                                )
                            }
                        }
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
                }
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Red animated marquee warning at the very top
                StoreWarningMarqueeBanner(
                    text = "قبل از هر خرید توضیحات را مطالعه فرمایید",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                // Sleek active tier status strip
                val tierBorder = when (normalizedTier) {
                    "gold" -> GoldAccent.copy(alpha = 0.65f)
                    "silver" -> Color(0xFFCBD5E1).copy(alpha = 0.55f)
                    else -> CharcoalBorder
                }
                val tierBg = when (normalizedTier) {
                    "gold" -> Color(0xFF28200F)
                    "silver" -> Color(0xFF1E242D)
                    else -> CharcoalSurface
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = tierBg,
                    border = BorderStroke(1.2.dp, tierBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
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
                                    "silver" -> StoreSilverLight
                                    else -> TextSecondary
                                },
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "سطح فعلی: $activeTierTitle",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = WarmWhite
                            )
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
                        tone = purchaseMessageTone ?: FeedbackTone.ERROR,
                        durationMs = if (canRetryPurchase) 7_000L else 4_000L,
                        onRetry = if (canRetryPurchase) onRetryPurchase else null,
                        onDismiss = onDismissMessage
                    )
                } else if (!infoMessage.isNullOrBlank()) {
                    LuxuryFeedbackBanner(
                        message = infoMessage,
                        tone = purchaseMessageTone ?: FeedbackTone.SUCCESS,
                        onDismiss = onDismissMessage
                    )
                }

                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(76.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LuxuryLoadingState(message = "در حال دریافت محصولات فروشگاه…")
                    }
                }

                // Section 1: Membership Panels — symmetric 2-column square grid
                StoreSectionBanner(
                    title = "پنل‌های عضویت",
                    accentColor = GoldLight,
                    countText = "۲ پنل",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                val isSilverActive = normalizedTier == "silver"
                val isGoldActive = normalizedTier == "gold"

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StoreSquareProductCard(
                            title = silverProduct.title,
                            priceAmount = silverProduct.priceToman,
                            metricChipText = "ضریب ۳X",
                            icon = Icons.Rounded.Verified,
                            iconDrawableRes = R.drawable.ic_medal_silver,
                            iconDrawableTint = null,
                            iconTestTagSuffix = "medal",
                            boardStyle = StoreBoardStyle.SILVER,
                            isCurrent = isSilverActive,
                            isDisabled = isSilverActive || isGoldActive || purchasingProductId != null,
                            isPurchasing = purchasingProductId == silverProduct.id,
                            buttonLabel = when {
                                isSilverActive -> "فعال است"
                                isGoldActive -> "طلایی فعال"
                                else -> "خرید با مایکت"
                            },
                            isDrawerExpanded = silverExpanded,
                            onToggleDrawer = { silverExpanded = !silverExpanded },
                            cardTestTag = "store_card_silver",
                            buttonTestTag = "btn_buy_silver",
                            drawerToggleTestTag = "drawer_toggle_silver",
                            onBuyClick = { onPurchaseProduct(silverProduct) },
                            modifier = Modifier.weight(1f)
                        )

                        StoreSquareProductCard(
                            title = goldProduct.title,
                            priceAmount = goldProduct.priceToman,
                            metricChipText = "ضریب ۶X",
                            icon = Icons.Rounded.WorkspacePremium,
                            iconDrawableRes = R.drawable.ic_medal_gold,
                            iconDrawableTint = null,
                            iconTestTagSuffix = "medal",
                            boardStyle = StoreBoardStyle.GOLD,
                            isCurrent = isGoldActive,
                            isDisabled = isGoldActive || purchasingProductId != null,
                            isPurchasing = purchasingProductId == goldProduct.id,
                            buttonLabel = if (isGoldActive) "فعال است" else "خرید با مایکت",
                            isDrawerExpanded = goldExpanded,
                            onToggleDrawer = { goldExpanded = !goldExpanded },
                            cardTestTag = "store_card_gold",
                            buttonTestTag = "btn_buy_gold",
                            drawerToggleTestTag = "drawer_toggle_gold",
                            onBuyClick = { onPurchaseProduct(goldProduct) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    StoreExpandableDetailDrawer(
                        visible = silverExpanded,
                        title = "توضیحات پنل نقره‌ای",
                        boardStyle = StoreBoardStyle.SILVER,
                        descriptionLines = listOf(
                            "هر مربع تبلیغ برابر ۳ امتیاز محاسبه می‌شود.",
                            "پکیج‌های ۵۰ و ۱۰۰ مربع نیز دقیقاً با ضریب ۳ محاسبه می‌شوند (۵۰ مربع = ۱۵۰ امتیاز، ۱۰۰ مربع = ۳۰۰ امتیاز).",
                            "ارتقا بلافاصله پس از تایید پرداخت مایکت فعال می‌شود."
                        ),
                        contentTestTag = "drawer_content_silver"
                    )

                    StoreExpandableDetailDrawer(
                        visible = goldExpanded,
                        title = "توضیحات پنل طلایی",
                        boardStyle = StoreBoardStyle.GOLD,
                        descriptionLines = listOf(
                            "بالاترین ضریب امتیاز مسابقه: هر مربع تبلیغ برابر ۶ امتیاز.",
                            "پکیج‌های ۵۰ و ۱۰۰ مربع نیز با ضریب ۶ محاسبه می‌شوند (۵۰ مربع = ۳۰۰ امتیاز، ۱۰۰ مربع = ۶۰۰ امتیاز).",
                            "ارتقا بلافاصله پس از تایید پرداخت مایکت فعال می‌شود."
                        ),
                        contentTestTag = "drawer_content_gold"
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Section 2: Square Unlock Packages — symmetric 2-column square grid, BOTH unified in EMERALD
                StoreSectionBanner(
                    title = "پکیج‌های بازگشایی مربع",
                    accentColor = StoreEmeraldLight,
                    countText = "۲ پکیج",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                val unlock100Pts = unlock100Product.unitsGranted * activeMultiplier
                val unlock50Pts = unlock50Product.unitsGranted * activeMultiplier

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StoreSquareProductCard(
                            title = "بازگشایی ۱۰۰ مربع",
                            priceAmount = unlock100Product.priceToman,
                            metricChipText = "+${unlock100Pts.toPersianDigits()} امتیاز",
                            icon = Icons.Rounded.AutoAwesome,
                            iconDrawableRes = R.drawable.ic_unlock_bolt,
                            iconDrawableTint = StoreEmeraldLight,
                            iconTestTagSuffix = "bolt",
                            boardStyle = StoreBoardStyle.EMERALD,
                            isCurrent = false,
                            isDisabled = purchasingProductId != null,
                            isPurchasing = purchasingProductId == unlock100Product.id,
                            buttonLabel = "خرید با مایکت",
                            isDrawerExpanded = unlock100Expanded,
                            onToggleDrawer = { unlock100Expanded = !unlock100Expanded },
                            cardTestTag = "store_card_unlock_100",
                            buttonTestTag = "btn_buy_unlock_100",
                            drawerToggleTestTag = "drawer_toggle_unlock_100",
                            onBuyClick = { onPurchaseProduct(unlock100Product) },
                            modifier = Modifier.weight(1f)
                        )

                        StoreSquareProductCard(
                            title = unlock50Product.title,
                            priceAmount = unlock50Product.priceToman,
                            metricChipText = "+${unlock50Pts.toPersianDigits()} امتیاز",
                            icon = Icons.Rounded.Bolt,
                            iconDrawableRes = R.drawable.ic_unlock_bolt,
                            iconDrawableTint = StoreEmeraldLight,
                            iconTestTagSuffix = "bolt",
                            boardStyle = StoreBoardStyle.EMERALD,
                            isCurrent = false,
                            isDisabled = purchasingProductId != null,
                            isPurchasing = purchasingProductId == unlock50Product.id,
                            buttonLabel = "خرید با مایکت",
                            isDrawerExpanded = unlock50Expanded,
                            onToggleDrawer = { unlock50Expanded = !unlock50Expanded },
                            cardTestTag = "store_card_unlock_50",
                            buttonTestTag = "btn_buy_unlock_50",
                            drawerToggleTestTag = "drawer_toggle_unlock_50",
                            onBuyClick = { onPurchaseProduct(unlock50Product) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    StoreExpandableDetailDrawer(
                        visible = unlock100Expanded,
                        title = "توضیحات بسته ۱۰۰ مربع و افزایش امتیاز",
                        boardStyle = StoreBoardStyle.EMERALD,
                        descriptionLines = listOf(
                            "بازگشایی آنی تا ۱۰۰ مربع باقی‌مانده چرخه امروز همراه با افزایش فوری امتیاز.",
                            "امتیاز این بسته با سطح فعلی شما ($activeTierTitle • ${activeMultiplier.toPersianDigits()}X): +${unlock100Pts.toPersianDigits()} امتیاز.",
                            "مقایسه سطوح: عادی +۱۰۰ • نقره‌ای +۳۰۰ • طلایی +۶۰۰ امتیاز.",
                            "این پکیج مصرفی است و قابل خرید مجدد می‌باشد."
                        ),
                        contentTestTag = "drawer_content_unlock_100"
                    )

                    StoreExpandableDetailDrawer(
                        visible = unlock50Expanded,
                        title = "توضیحات بسته ۵۰ مربع",
                        boardStyle = StoreBoardStyle.EMERALD,
                        descriptionLines = listOf(
                            "بازگشایی آنی تا ۵۰ مربع باقی‌مانده چرخه امروز همراه با افزایش فوری امتیاز.",
                            "امتیاز این بسته با سطح فعلی شما ($activeTierTitle • ${activeMultiplier.toPersianDigits()}X): +${unlock50Pts.toPersianDigits()} امتیاز.",
                            "مقایسه سطوح: عادی +۵۰ • نقره‌ای +۱۵۰ • طلایی +۳۰۰ امتیاز.",
                            "این پکیج مصرفی است و قابل خرید مجدد می‌باشد."
                        ),
                        contentTestTag = "drawer_content_unlock_50"
                    )
                }

                // Compact Myket Security Footer
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = DarkGraySurface.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, CharcoalBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ShoppingBag,
                            contentDescription = null,
                            tint = GoldLight,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "پرداخت امن و تایید آنی از درگاه مایکت",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                // Generous bottom clearance above the floating bottom navigation bar
                Spacer(modifier = Modifier.height(116.dp))
            }
        }
    }
}

@Composable
private fun StoreSectionBanner(
    title: String,
    accentColor: Color,
    countText: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(accentColor)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp
                ),
                color = WarmWhite
            )
        }

        Surface(
            shape = CircleShape,
            color = accentColor.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f))
        ) {
            Text(
                text = countText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = accentColor,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun StoreWarningMarqueeBanner(
    text: String,
    modifier: Modifier = Modifier
) {
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var textWidthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val durationMs = remember(containerWidthPx, textWidthPx, density) {
        val totalDp = (containerWidthPx + textWidthPx) / density
        (totalDp / 22f * 1000f).toInt().coerceIn(10000, 40000)
    }
    val infiniteTransition = rememberInfiniteTransition(label = "store_warning_marquee")
    val progressState = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(durationMs / 3, StartOffsetType.FastForward)
        ),
        label = "store_warning_progress"
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.Transparent,
        border = BorderStroke(1.3.dp, Color(0xFFFCA5A5).copy(alpha = 0.85f)),
        shadowElevation = 4.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("store_warning_marquee_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF991B1B), Color(0xFFDC2626), Color(0xFFB91C1C))
                    )
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = "هشدار خرید",
                tint = Color.White,
                modifier = Modifier.size(19.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clipToBounds()
                        .onSizeChanged { containerWidthPx = it.width },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(
                        modifier = Modifier.graphicsLayer {
                            val startX = -textWidthPx.toFloat()
                            val endX = containerWidthPx.toFloat()
                            translationX = if (containerWidthPx > 0 && textWidthPx > 0) {
                                startX + (endX - startX) * progressState.value
                            } else {
                                0f
                            }
                        }
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.5.sp
                            ),
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .onSizeChanged { textWidthPx = it.width }
                                .testTag("store_warning_marquee_text")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StoreSquareProductCard(
    title: String,
    priceAmount: Long,
    metricChipText: String,
    icon: ImageVector,
    iconDrawableRes: Int? = null,
    iconDrawableTint: Color? = null,
    iconTestTagSuffix: String = "medal",
    boardStyle: StoreBoardStyle,
    isCurrent: Boolean,
    isDisabled: Boolean,
    isPurchasing: Boolean,
    buttonLabel: String,
    isDrawerExpanded: Boolean,
    onToggleDrawer: () -> Unit,
    cardTestTag: String,
    buttonTestTag: String,
    drawerToggleTestTag: String,
    onBuyClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = remember(boardStyle) { paletteFor(boardStyle) }
    val shape = RoundedCornerShape(22.dp)
    val chevronRotation by animateFloatAsState(
        targetValue = if (isDrawerExpanded) 180f else 0f,
        animationSpec = spring(stiffness = 500f, dampingRatio = 0.75f),
        label = "square_drawer_chevron_rotation"
    )
    val formattedNumber = remember(priceAmount) { formatNumberPersian(priceAmount) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Crisp square-proportioned luxury product tile
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 216.dp)
                .shadow(
                    elevation = 10.dp,
                    shape = shape,
                    ambientColor = palette.glowColor,
                    spotColor = palette.glowColor
                )
                .clip(shape)
                .background(palette.cardGradient)
                .border(
                    width = if (isCurrent || isDrawerExpanded) 2.2.dp else 1.4.dp,
                    brush = palette.borderBrush,
                    shape = shape
                )
                .testTag(cardTestTag)
        ) {
            // Subtle radial spotlight behind the product emblem for depth
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .size(72.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(palette.glowColor, Color.Transparent)
                        ),
                        shape = CircleShape
                    )
            )

            // Active status check indicator pinned cleanly to top-end
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(ObsidianBlack.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "فعال",
                        tint = StoreEmeraldLight,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 11.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Centered luminous emblem square (Silver Medal / Gold Medal / Emerald Bolt)
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.iconBoxBg)
                        .border(1.dp, palette.chipBorder, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (iconDrawableRes != null) {
                        Image(
                            painter = painterResource(id = iconDrawableRes),
                            contentDescription = title,
                            contentScale = ContentScale.Fit,
                            colorFilter = iconDrawableTint?.let { ColorFilter.tint(it) },
                            modifier = Modifier
                                .size(if (iconDrawableTint != null) 34.dp else 46.dp)
                                .testTag("${cardTestTag}_$iconTestTagSuffix")
                        )
                    } else {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Crisp centered title
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.sp
                    ),
                    color = palette.titleColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(5.dp))

                // Compact luminous metric chip (3X, 6X, +100 امتیاز, +50 امتیاز)
                Surface(
                    shape = CircleShape,
                    color = palette.chipBg,
                    border = BorderStroke(1.dp, palette.chipBorder)
                ) {
                    Text(
                        text = metricChipText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        ),
                        color = palette.accent,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // High-contrast compact price badge
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = ObsidianBlack.copy(alpha = 0.56f),
                    border = BorderStroke(1.dp, palette.chipBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formattedNumber,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = 14.5.sp
                            ),
                            color = palette.accent,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "تومان",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = TextSecondary,
                            maxLines = 1
                        )
                    }
                }

                Spacer(modifier = Modifier.height(9.dp))

                // Full-width gradient CTA button (>= 48.dp touch target)
                val buttonEnabled = !isDisabled && !isPurchasing
                val buttonShape = RoundedCornerShape(12.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(buttonShape)
                        .background(
                            brush = if (buttonEnabled) palette.buttonBrush else Brush.horizontalGradient(
                                listOf(DarkGraySurface, DarkGraySurface)
                            )
                        )
                        .then(
                            if (!buttonEnabled) Modifier.border(1.dp, palette.dividerColor, buttonShape)
                            else Modifier
                        )
                ) {
                    Button(
                        onClick = onBuyClick,
                        enabled = buttonEnabled,
                        shape = buttonShape,
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.Transparent,
                            contentColor = ObsidianBlack,
                            disabledContainerColor = Color.Transparent,
                            disabledContentColor = TextSecondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(buttonTestTag)
                    ) {
                        if (isPurchasing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = ObsidianBlack
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "مایکت…",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
                                maxLines = 1
                            )
                        } else {
                            Icon(
                                imageVector = if (isCurrent) Icons.Rounded.CheckCircle else Icons.Rounded.ShoppingBag,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = buttonLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Sleek aligned description drawer toggle chip beneath each square tile (>= 48.dp touch target)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (isDrawerExpanded) palette.chipBg else DarkGraySurface.copy(alpha = 0.72f),
            border = BorderStroke(
                width = if (isDrawerExpanded) 1.2.dp else 1.dp,
                color = if (isDrawerExpanded) palette.accent.copy(alpha = 0.75f) else palette.dividerColor
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggleDrawer)
                .testTag(drawerToggleTestTag)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = if (isDrawerExpanded) palette.accent else TextSecondary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "توضیحات",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (isDrawerExpanded) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 11.5.sp
                    ),
                    color = if (isDrawerExpanded) palette.accent else TextSecondary,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.width(3.dp))
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = if (isDrawerExpanded) "بستن توضیحات" else "باز کردن توضیحات",
                    tint = if (isDrawerExpanded) palette.accent else TextSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(chevronRotation)
                )
            }
        }
    }
}

@Composable
private fun StoreExpandableDetailDrawer(
    visible: Boolean,
    title: String,
    boardStyle: StoreBoardStyle,
    descriptionLines: List<String>,
    contentTestTag: String
) {
    val palette = remember(boardStyle) { paletteFor(boardStyle) }

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(animationSpec = spring(stiffness = 420f, dampingRatio = 0.85f)) + fadeIn(),
        exit = shrinkVertically(animationSpec = tween(durationMillis = 180)) + fadeOut()
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = ObsidianBlack.copy(alpha = 0.78f),
            border = BorderStroke(1.2.dp, palette.chipBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(contentTestTag)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.chipBg.copy(alpha = 0.25f))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = palette.accent
                    )
                }
                HorizontalDivider(thickness = 1.dp, color = palette.dividerColor)
                descriptionLines.forEach { line ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = palette.accent,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = WarmWhite.copy(alpha = 0.92f)
                        )
                    }
                }
            }
        }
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

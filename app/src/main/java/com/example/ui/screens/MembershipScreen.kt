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
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Red animated marquee warning at the very top
                StoreWarningMarqueeBanner(
                    text = "قبل از هر خرید توضیحات را مطالعه فرمایید",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                // Compact active tier summary row
                LuxuryCard(
                    borderColor = when (normalizedTier) {
                        "gold" -> GoldAccent
                        "silver" -> SilverAccent
                        else -> CharcoalBorder
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.widthIn(max = 600.dp)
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
                            .height(84.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LuxuryLoadingState(message = "در حال دریافت محصولات فروشگاه…")
                    }
                }

                // Section 1: Membership Panels
                LuxurySectionHeader(
                    title = "پنل‌های عضویت",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                val isSilverActive = normalizedTier == "silver"
                val isGoldActive = normalizedTier == "gold"

                StoreExpandableCard(
                    title = silverProduct.title,
                    priceText = formatTomanPersian(silverProduct.priceToman),
                    compactBadgeText = "ضریب ۳X • ۳ امتیاز هر مربع",
                    compactBadgeTone = LuxuryBadgeTone.SILVER,
                    icon = Icons.Rounded.Verified,
                    accentColor = SilverAccent,
                    isHighlight = false,
                    isCurrent = isSilverActive,
                    isDisabled = isSilverActive || isGoldActive || purchasingProductId != null,
                    isPurchasing = purchasingProductId == silverProduct.id,
                    buttonLabel = when {
                        isSilverActive -> "فعال است"
                        isGoldActive -> "سطح طلایی فعال است"
                        else -> "خرید با مایکت"
                    },
                    drawerLabel = "توضیحات پنل نقره‌ای",
                    isExpanded = silverExpanded,
                    onToggleExpanded = { silverExpanded = !silverExpanded },
                    descriptionLines = listOf(
                        "با فعال‌سازی پنل نقره‌ای، هر مربع تبلیغ برابر ۳ امتیاز محاسبه می‌شود.",
                        "پکیج‌های بازگشایی ۵۰ و ۱۰۰ مربع نیز دقیقاً با ضریب ۳ محاسبه می‌شوند (۵۰ مربع = ۱۵۰ امتیاز، ۱۰۰ مربع = ۳۰۰ امتیاز).",
                        "پرداخت از طریق مایکت انجام شده و ارتقا بلافاصله پس از تایید فعال می‌شود."
                    ),
                    buttonTestTag = "btn_buy_silver",
                    drawerToggleTestTag = "drawer_toggle_silver",
                    drawerContentTestTag = "drawer_content_silver",
                    onBuyClick = { onPurchaseProduct(silverProduct) }
                )

                StoreExpandableCard(
                    title = goldProduct.title,
                    priceText = formatTomanPersian(goldProduct.priceToman),
                    compactBadgeText = "ضریب ۶X • ۶ امتیاز هر مربع",
                    compactBadgeTone = LuxuryBadgeTone.GOLD,
                    icon = Icons.Rounded.WorkspacePremium,
                    accentColor = GoldAccent,
                    isHighlight = true,
                    isCurrent = isGoldActive,
                    isDisabled = isGoldActive || purchasingProductId != null,
                    isPurchasing = purchasingProductId == goldProduct.id,
                    buttonLabel = if (isGoldActive) "فعال است" else "خرید با مایکت",
                    drawerLabel = "توضیحات پنل طلایی",
                    isExpanded = goldExpanded,
                    onToggleExpanded = { goldExpanded = !goldExpanded },
                    descriptionLines = listOf(
                        "بالاترین سطح عضویت مسابقه با ضریب ۶ برابری برای هر مربع تبلیغ.",
                        "پکیج‌های بازگشایی ۵۰ و ۱۰۰ مربع نیز با ضریب ۶ محاسبه می‌شوند (۵۰ مربع = ۳۰۰ امتیاز، ۱۰۰ مربع = ۶۰۰ امتیاز).",
                        "پرداخت از طریق مایکت انجام شده و ارتقا بلافاصله پس از تایید فعال می‌شود."
                    ),
                    buttonTestTag = "btn_buy_gold",
                    drawerToggleTestTag = "drawer_toggle_gold",
                    drawerContentTestTag = "drawer_content_gold",
                    onBuyClick = { onPurchaseProduct(goldProduct) }
                )

                Spacer(modifier = Modifier.height(2.dp))

                // Section 2: Square Unlock Packages
                LuxurySectionHeader(
                    title = "پکیج‌های بازگشایی مربع",
                    modifier = Modifier.widthIn(max = 600.dp)
                )

                val unlock100Pts = unlock100Product.unitsGranted * activeMultiplier
                StoreExpandableCard(
                    title = unlock100Product.title,
                    priceText = formatTomanPersian(unlock100Product.priceToman),
                    compactBadgeText = "+${unlock100Pts.toPersianDigits()} امتیاز",
                    compactBadgeTone = LuxuryBadgeTone.GOLD,
                    icon = Icons.Rounded.AutoAwesome,
                    accentColor = GoldAccent,
                    isHighlight = true,
                    isCurrent = false,
                    isDisabled = purchasingProductId != null,
                    isPurchasing = purchasingProductId == unlock100Product.id,
                    buttonLabel = "خرید با مایکت",
                    drawerLabel = "توضیحات بسته ۱۰۰ مربع",
                    isExpanded = unlock100Expanded,
                    onToggleExpanded = { unlock100Expanded = !unlock100Expanded },
                    descriptionLines = listOf(
                        "بازگشایی آنی تا ۱۰۰ مربع باقی‌مانده از چرخه امروز همراه با افزایش فوری امتیاز.",
                        "امتیاز این بسته با سطح فعلی شما ($activeTierTitle • ${activeMultiplier.toPersianDigits()}X): +${unlock100Pts.toPersianDigits()} امتیاز.",
                        "مقایسه سطوح: عادی +۱۰۰ • نقره‌ای +۳۰۰ • طلایی +۶۰۰ امتیاز.",
                        "این پکیج مصرفی است و در صورت تمایل قابل خرید مجدد است."
                    ),
                    buttonTestTag = "btn_buy_unlock_100",
                    drawerToggleTestTag = "drawer_toggle_unlock_100",
                    drawerContentTestTag = "drawer_content_unlock_100",
                    onBuyClick = { onPurchaseProduct(unlock100Product) }
                )

                val unlock50Pts = unlock50Product.unitsGranted * activeMultiplier
                StoreExpandableCard(
                    title = unlock50Product.title,
                    priceText = formatTomanPersian(unlock50Product.priceToman),
                    compactBadgeText = "+${unlock50Pts.toPersianDigits()} امتیاز",
                    compactBadgeTone = LuxuryBadgeTone.SUCCESS,
                    icon = Icons.Rounded.Bolt,
                    accentColor = SuccessGreen,
                    isHighlight = false,
                    isCurrent = false,
                    isDisabled = purchasingProductId != null,
                    isPurchasing = purchasingProductId == unlock50Product.id,
                    buttonLabel = "خرید با مایکت",
                    drawerLabel = "توضیحات بسته ۵۰ مربع",
                    isExpanded = unlock50Expanded,
                    onToggleExpanded = { unlock50Expanded = !unlock50Expanded },
                    descriptionLines = listOf(
                        "بازگشایی آنی تا ۵۰ مربع باقی‌مانده از چرخه امروز همراه با افزایش فوری امتیاز.",
                        "امتیاز این بسته با سطح فعلی شما ($activeTierTitle • ${activeMultiplier.toPersianDigits()}X): +${unlock50Pts.toPersianDigits()} امتیاز.",
                        "مقایسه سطوح: عادی +۵۰ • نقره‌ای +۱۵۰ • طلایی +۳۰۰ امتیاز.",
                        "این پکیج مصرفی است و در صورت تمایل قابل خرید مجدد است."
                    ),
                    buttonTestTag = "btn_buy_unlock_50",
                    drawerToggleTestTag = "drawer_toggle_unlock_50",
                    drawerContentTestTag = "drawer_content_unlock_50",
                    onBuyClick = { onPurchaseProduct(unlock50Product) }
                )

                // Compact Myket Security Footer
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = DarkGraySurface.copy(alpha = 0.65f),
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

                Spacer(modifier = Modifier.height(104.dp))
            }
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = "هشدار خرید",
                tint = Color.White,
                modifier = Modifier.size(20.dp)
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
private fun StoreExpandableCard(
    title: String,
    priceText: String,
    compactBadgeText: String,
    compactBadgeTone: LuxuryBadgeTone,
    icon: ImageVector,
    accentColor: Color,
    isHighlight: Boolean,
    isCurrent: Boolean,
    isDisabled: Boolean,
    isPurchasing: Boolean,
    buttonLabel: String,
    drawerLabel: String,
    isExpanded: Boolean,
    onToggleExpanded: () -> Unit,
    descriptionLines: List<String>,
    buttonTestTag: String,
    drawerToggleTestTag: String,
    drawerContentTestTag: String,
    onBuyClick: () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = spring(stiffness = 500f, dampingRatio = 0.75f),
        label = "drawer_chevron_rotation"
    )

    val cardContent: @Composable () -> Unit = {
        // Row 1: Title + Icon | Price badge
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
                    tint = if (isHighlight) GoldLight else accentColor,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (isHighlight) GoldLight else WarmWhite
                )
                if (isCurrent) {
                    Spacer(modifier = Modifier.width(6.dp))
                    LuxuryBadge(
                        text = "فعال",
                        icon = Icons.Rounded.CheckCircle,
                        tone = LuxuryBadgeTone.SUCCESS
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            LuxuryBadge(
                text = priceText,
                tone = when {
                    isHighlight -> LuxuryBadgeTone.GOLD
                    accentColor == SilverAccent -> LuxuryBadgeTone.SILVER
                    accentColor == SuccessGreen -> LuxuryBadgeTone.SUCCESS
                    else -> LuxuryBadgeTone.NEUTRAL
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Row 2: Single clean highlight badge + compact Buy button side by side
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LuxuryBadge(
                text = compactBadgeText,
                tone = compactBadgeTone
            )

            Spacer(modifier = Modifier.width(10.dp))

            Button(
                onClick = onBuyClick,
                enabled = !isDisabled && !isPurchasing,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = when {
                        isHighlight -> GoldAccent
                        accentColor == SuccessGreen -> SuccessGreen
                        else -> SilverAccent
                    },
                    contentColor = ObsidianBlack,
                    disabledContainerColor = DarkGraySurface,
                    disabledContentColor = TextSecondary
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(buttonTestTag)
            ) {
                if (isPurchasing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = ObsidianBlack
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "اتصال…",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                } else {
                    Text(
                        text = buttonLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        LuxuryHairlineDivider(useGoldAccent = isHighlight)

        // Drawer Toggle Bar (>= 48.dp touch target)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleExpanded)
                .padding(horizontal = 4.dp, vertical = 8.dp)
                .testTag(drawerToggleTestTag),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = if (isExpanded) GoldLight else TextSecondary,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = drawerLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (isExpanded) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (isExpanded) GoldLight else TextSecondary
                )
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = if (isExpanded) "بستن توضیحات" else "باز کردن توضیحات",
                tint = if (isExpanded) GoldLight else TextSecondary,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(chevronRotation)
            )
        }

        // Collapsible Drawer Body
        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(animationSpec = spring(stiffness = 420f, dampingRatio = 0.85f)) + fadeIn(),
            exit = shrinkVertically(animationSpec = tween(durationMillis = 180)) + fadeOut()
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ObsidianBlack.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, if (isHighlight) LuxuryBorderStrong else CharcoalBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag(drawerContentTestTag)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    descriptionLines.forEach { line ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = if (isHighlight) GoldLight else accentColor,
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

    if (isHighlight) {
        LuxuryHighlightCard(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            modifier = Modifier.widthIn(max = 600.dp)
        ) { cardContent() }
    } else {
        LuxuryCard(
            borderColor = if (isCurrent) accentColor else CharcoalBorder,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            modifier = Modifier.widthIn(max = 600.dp)
        ) { cardContent() }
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

package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.RewardClaimRecord
import com.example.ui.components.FeedbackTone
import com.example.ui.components.LuxuryBadge
import com.example.ui.components.LuxuryBadgeTone
import com.example.ui.components.LuxuryCard
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.components.LuxuryHairlineDivider
import com.example.ui.components.LuxuryHighlightCard
import com.example.ui.components.LuxuryLoadingState
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.LuxuryTopBar
import com.example.ui.components.toPersianDigits
import com.example.ui.theme.*
import com.example.viewmodel.MainUiState
import com.example.viewmodel.MainViewModel

@Composable
fun PrizesScreen(
    viewModel: MainViewModel,
    uiState: MainUiState,
    onBack: (() -> Unit)? = null
) {
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        viewModel.loadRewardsData()
    }

    BackHandler(enabled = onBack != null) {
        onBack?.invoke()
    }

    LuxuryScreenCanvas {
        Column(modifier = Modifier.fillMaxSize()) {
            LuxuryTopBar(
                title = "جایزه دوره",
                onBack = onBack,
                trailingContent = {
                    IconButton(
                        onClick = { viewModel.loadRewardsData() },
                        enabled = !uiState.isRewardsLoading,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("prizes_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "به‌روزرسانی جایزه دوره",
                            tint = if (uiState.isRewardsLoading) TextMuted else GoldLight,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (uiState.isRewardsLoading) {
                    LuxuryLoadingState(message = "در حال دریافت جایزه دوره…")
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .navigationBarsPadding()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (!uiState.rewardsErrorMessage.isNullOrBlank()) {
                            LuxuryFeedbackBanner(
                                message = uiState.rewardsErrorMessage,
                                tone = FeedbackTone.ERROR,
                                onRetry = { viewModel.loadRewardsData() },
                                onDismiss = { viewModel.clearRewardsMessages() }
                            )
                        } else if (!uiState.claimSuccessMessage.isNullOrBlank()) {
                            LuxuryFeedbackBanner(
                                message = uiState.claimSuccessMessage,
                                tone = FeedbackTone.SUCCESS,
                                onDismiss = { viewModel.clearRewardsMessages() }
                            )
                        }

                        SingleGiftBannerCard(
                            heroTitle = uiState.rewardAppearance.heroTitle.ifBlank { "جایزه ویژه دوره جاری" }
                        )

                        // Concise 3-Step Overview
                        LuxuryCard(
                            borderColor = CharcoalBorder,
                            contentPadding = PaddingValues(18.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                PrizeGuideStepRow(
                                    stepNumber = "۱",
                                    title = "تکمیل مربع‌های روزانه",
                                    description = "هر روز امتیاز بیشتر جمع‌آوری کنید."
                                )
                                LuxuryHairlineDivider()
                                PrizeGuideStepRow(
                                    stepNumber = "۲",
                                    title = "صعود در جدول رتبه‌بندی",
                                    description = "رتبه نهایی پایان دوره ملاک انتخاب برنده است."
                                )
                                LuxuryHairlineDivider()
                                PrizeGuideStepRow(
                                    stepNumber = "۳",
                                    title = "دریافت بدون کسر امتیاز",
                                    description = "تیم پشتیبانی مستقیماً با برندگان هماهنگ می‌کند."
                                )
                            }
                        }

                        ClaimsHistorySection(
                            claims = uiState.userClaimsHistory,
                            isOffline = uiState.isClaimsHistoryOffline
                        )

                        Spacer(modifier = Modifier.height(104.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun ClaimsHistorySection(
    claims: List<RewardClaimRecord>,
    isOffline: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("claims_history_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = GoldLight,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "سوابق جوایز و هدایا",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = WarmWhite
                )
            }
            if (isOffline) {
                LuxuryBadge(
                    text = "نمایش آفلاین",
                    icon = Icons.Rounded.CloudOff,
                    tone = LuxuryBadgeTone.WARNING
                )
            }
        }

        if (claims.isEmpty()) {
            LuxuryCard(
                modifier = Modifier.testTag("claims_history_empty"),
                borderColor = CharcoalBorder,
                contentPadding = PaddingValues(16.dp)
            ) {
                Text(
                    text = "هنوز درخواست جایزه‌ای ثبت نشده است.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        } else {
            claims.forEach { claim ->
                ClaimHistoryCard(claim = claim)
            }
        }
    }
}

@Composable
fun ClaimHistoryCard(claim: RewardClaimRecord) {
    val (statusLabel, statusTone) = when (claim.status.uppercase()) {
        "APPROVED" -> "تایید شده" to LuxuryBadgeTone.SUCCESS
        "SHIPPED", "SENT", "DELIVERED" -> "ارسال شده" to LuxuryBadgeTone.GOLD
        "REJECTED", "CANCELLED" -> "رد شده" to LuxuryBadgeTone.ERROR
        else -> "در حال بررسی" to LuxuryBadgeTone.WARNING
    }

    LuxuryCard(
        modifier = Modifier.testTag("claim_history_item_${claim.id}"),
        borderColor = CharcoalBorder,
        contentPadding = PaddingValues(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = claim.rewardTitle.ifBlank { "درخواست جایزه" },
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = WarmWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            LuxuryBadge(text = statusLabel, tone = statusTone)
        }

        Spacer(modifier = Modifier.height(10.dp))
        LuxuryHairlineDivider()
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "کد پیگیری: ${claim.trackingCode.ifBlank { claim.id }.toPersianDigits()}",
                style = MaterialTheme.typography.labelMedium,
                color = GoldLight
            )
            if (claim.costPoints > 0) {
                Text(
                    text = "${com.example.ui.components.formatNumberPersian(claim.costPoints)} امتیاز",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
        }

        if (claim.trackingNumber.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "کد مرسوله پستی: ${claim.trackingNumber.toPersianDigits()}",
                style = MaterialTheme.typography.labelSmall,
                color = WarmWhite.copy(alpha = 0.85f)
            )
        }

        if (claim.createdAt.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "تاریخ ثبت: ${claim.createdAt.take(16).replace("T", " ").toPersianDigits()}",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted
            )
        }
    }
}

@Composable
private fun PrizeGuideStepRow(
    stepNumber: String,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${stepNumber.toPersianDigits()}.",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
            color = GoldLight,
            modifier = Modifier.width(24.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = WarmWhite
            )
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
    }
}

@Composable
fun SingleGiftBannerCard(
    heroTitle: String = "جایزه ویژه دوره جاری"
) {
    LuxuryHighlightCard(
        modifier = Modifier.testTag("gift_banner_card"),
        contentPadding = PaddingValues(0.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1916f / 821f)
                .background(ObsidianBlack),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.banner_gift_fixed),
                contentDescription = heroTitle,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, CharcoalSurface.copy(alpha = 0.85f))
                        )
                    )
            )

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp)
            ) {
                LuxuryBadge(
                    text = "جایزه فعال",
                    icon = Icons.Rounded.CardGiftcard,
                    tone = LuxuryBadgeTone.GOLD
                )
            }
        }

        LuxuryHairlineDivider(useGoldAccent = true)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Text(
                text = heroTitle,
                style = MaterialTheme.typography.headlineSmall,
                color = WarmWhite,
                modifier = Modifier.testTag("gift_banner_caption")
            )
        }
    }
}

package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.receipt.PaymentReceipt
import com.example.receipt.PersianDateFormatter
import com.example.ui.components.FeedbackTone
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.components.LuxuryHairlineDivider
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.LuxuryTopBar
import com.example.ui.components.toPersianDigits
import com.example.ui.theme.*

@Composable
fun ReceiptsHistoryScreen(
    receipts: List<PaymentReceipt>,
    isExporting: Boolean,
    actionMessage: String?,
    actionIsError: Boolean,
    onDismissActionMessage: () -> Unit,
    onViewReceipt: (PaymentReceipt) -> Unit,
    onSaveReceiptImage: (PaymentReceipt) -> Unit,
    onShareReceiptImage: (PaymentReceipt) -> Unit,
    onBack: (() -> Unit)? = null
) {
    BackHandler(enabled = onBack != null) {
        onBack?.invoke()
    }

    val realReceipts = remember(receipts) { receipts.filter { !it.isTest } }

    LuxuryScreenCanvas {
        Column(modifier = Modifier.fillMaxSize()) {
            LuxuryTopBar(
                title = "رسیدهای پرداخت من",
                subtitle = "${realReceipts.size.toPersianDigits()} رسید ثبت‌شده",
                onBack = onBack,
                backTestTag = "btn_receipts_back"
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(10.dp))

                if (!actionMessage.isNullOrBlank()) {
                    LuxuryFeedbackBanner(
                        message = actionMessage,
                        tone = if (actionIsError) FeedbackTone.ERROR else FeedbackTone.SUCCESS,
                        onDismiss = onDismissActionMessage
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (realReceipts.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(DarkGraySurface)
                                    .border(1.dp, GoldAccent.copy(alpha = 0.35f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ReceiptLong,
                                    contentDescription = "بدون رسید",
                                    tint = GoldLight,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "هنوز رسیدی ثبت نشده است",
                                style = MaterialTheme.typography.titleMedium,
                                color = WarmWhite,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "پس از هر پرداخت موفق در درگاه مایکت، رسید رسمی به‌صورت خودکار اینجا ذخیره شده و به‌صورت تصویر بدون اینترنت قابل مشاهده و اشتراک‌گذاری خواهد بود.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .weight(1f)
                            .navigationBarsPadding(),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 116.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(
                            items = realReceipts,
                            key = { it.receiptId }
                        ) { receipt ->
                            ReceiptHistoryCard(
                                receipt = receipt,
                                isExporting = isExporting,
                                onView = { onViewReceipt(receipt) },
                                onSaveImage = { onSaveReceiptImage(receipt) },
                                onShareImage = { onShareReceiptImage(receipt) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiptHistoryCard(
    receipt: PaymentReceipt,
    isExporting: Boolean,
    onView: () -> Unit,
    onSaveImage: () -> Unit,
    onShareImage: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = CharcoalSurface,
        border = BorderStroke(
            width = 1.2.dp,
            color = GoldAccent.copy(alpha = 0.35f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onView)
            .testTag("receipt_history_card_${receipt.receiptId}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = StoreEmeraldAccent.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, StoreEmeraldAccent.copy(alpha = 0.55f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = StoreEmeraldLight,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "موفق",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = StoreEmeraldLight,
                            maxLines = 1
                        )
                    }
                }

                Text(
                    text = PersianDateFormatter.formatAmountToman(receipt.amountToman),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = GoldLight
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = receipt.productTitle,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = WarmWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "تاریخ: ${receipt.formattedDateTime}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Text(
                    text = "شماره پیگیری: ${receipt.trackingNumber}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted
                )
            }

            LuxuryHairlineDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onView,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = null,
                        tint = GoldLight,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("مشاهده", style = MaterialTheme.typography.labelMedium, color = WarmWhite)
                }

                OutlinedButton(
                    onClick = onSaveImage,
                    enabled = !isExporting,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CharcoalBorder),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        tint = StoreEmeraldLight,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("ذخیره تصویر", style = MaterialTheme.typography.labelMedium, color = WarmWhite, maxLines = 1)
                }

                OutlinedButton(
                    onClick = onShareImage,
                    enabled = !isExporting,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CharcoalBorder),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        tint = GoldLight,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("اشتراک", style = MaterialTheme.typography.labelMedium, color = WarmWhite)
                }
            }
        }
    }
}

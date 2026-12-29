package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.receipt.PaymentReceipt
import com.example.receipt.PersianDateFormatter
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun ReceiptDetailModal(
    receipt: PaymentReceipt,
    isExporting: Boolean,
    actionMessage: String?,
    actionIsError: Boolean,
    onDismissActionMessage: () -> Unit,
    onSaveImage: (PaymentReceipt) -> Unit,
    onShareImage: (PaymentReceipt) -> Unit,
    onDismiss: () -> Unit
) {
    var replayTrigger by remember(receipt.receiptId) { mutableIntStateOf(0) }

    val cardScale = remember { Animatable(0.88f) }
    val cardAlpha = remember { Animatable(0f) }
    val ringProgress = remember { Animatable(0f) }
    val checkProgress = remember { Animatable(0f) }
    val shimmerProgress = remember { Animatable(-0.5f) }

    LaunchedEffect(receipt.receiptId, replayTrigger) {
        cardScale.snapTo(0.88f)
        cardAlpha.snapTo(0f)
        ringProgress.snapTo(0f)
        checkProgress.snapTo(0f)
        shimmerProgress.snapTo(-0.5f)

        launch { cardAlpha.animateTo(1f, tween(300, easing = FastOutSlowInEasing)) }
        launch { cardScale.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 360f)) }
        launch { ringProgress.animateTo(1f, tween(650, easing = FastOutSlowInEasing)) }
        launch {
            delay(260)
            checkProgress.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
        }
        launch {
            delay(360)
            shimmerProgress.animateTo(1.5f, tween(980, easing = FastOutSlowInEasing))
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "receipt_glow_pulse")
    val glowPulse by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_pulse_value"
    )
    val idleSheen by infiniteTransition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(4200, delayMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "idle_sheen"
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianBlack.copy(alpha = 0.88f))
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Official Luxury Digital Receipt Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = cardScale.value
                            scaleY = cardScale.value
                            alpha = cardAlpha.value
                        }
                        .clip(RoundedCornerShape(26.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF1A1813), Color(0xFF0E0E0E), Color(0xFF151412))
                            )
                        )
                        .border(
                            width = 1.6.dp,
                            brush = Brush.linearGradient(
                                listOf(
                                    GoldLight.copy(alpha = 0.9f),
                                    GoldAccent.copy(alpha = 0.5f),
                                    StoreEmeraldLight.copy(alpha = 0.7f)
                                )
                            ),
                            shape = RoundedCornerShape(26.dp)
                        )
                        .clipToBounds()
                        .testTag("receipt_detail_card")
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    StoreEmeraldAccent.copy(alpha = 0.22f * glowPulse),
                                    Color.Transparent
                                ),
                                center = Offset(size.width / 2f, size.height * 0.16f),
                                radius = size.width * 0.52f
                            ),
                            center = Offset(size.width / 2f, size.height * 0.16f),
                            radius = size.width * 0.52f
                        )

                        val activeSweep = if (shimmerProgress.value < 1.49f) shimmerProgress.value else idleSheen
                        val sweepX = size.width * activeSweep
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.08f),
                                    GoldLight.copy(alpha = 0.11f),
                                    Color.Transparent
                                ),
                                start = Offset(sweepX - size.width * 0.25f, 0f),
                                end = Offset(sweepX + size.width * 0.25f, size.height * 0.75f)
                            )
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Top Brand Row + Close Button
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_app_trophy),
                                    contentDescription = "لوگوی رقابت کن، جایزه ببر",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                        .border(1.dp, GoldAccent.copy(alpha = 0.65f), RoundedCornerShape(11.dp))
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "رقابت کن، جایزه ببر",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                                        color = WarmWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "رسید رسمی پرداخت دیجیتال",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GoldLight
                                    )
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("btn_receipt_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "بستن رسید",
                                    tint = TextSecondary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Animated Green Checkmark Emblem with Sparkles
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .testTag("receipt_animated_checkmark"),
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val radius = size.minDimension * 0.34f

                                drawCircle(
                                    color = StoreEmeraldAccent.copy(alpha = 0.16f * ringProgress.value),
                                    radius = radius * 1.24f
                                )
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            StoreEmeraldAccent.copy(alpha = 0.38f),
                                            StoreEmeraldAccent.copy(alpha = 0.12f)
                                        ),
                                        center = Offset(cx, cy),
                                        radius = radius
                                    ),
                                    radius = radius * ringProgress.value
                                )
                                drawArc(
                                    color = StoreEmeraldLight,
                                    startAngle = -90f,
                                    sweepAngle = 360f * ringProgress.value,
                                    useCenter = false,
                                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                                    topLeft = Offset(cx - radius, cy - radius),
                                    size = Size(radius * 2f, radius * 2f)
                                )

                                if (ringProgress.value > 0.35f) {
                                    val sparkAlpha = ((ringProgress.value - 0.35f) / 0.65f).coerceIn(0f, 1f)
                                    val count = 8
                                    for (i in 0 until count) {
                                        val angle = (i * (360f / count) - 22f) * (PI / 180.0)
                                        val dist = radius * (1.30f + 0.16f * sparkAlpha)
                                        val px = cx + (cos(angle) * dist).toFloat()
                                        val py = cy + (sin(angle) * dist).toFloat()
                                        drawCircle(
                                            color = (if (i % 2 == 0) GoldLight else StoreEmeraldLight)
                                                .copy(alpha = sparkAlpha * 0.85f),
                                            radius = if (i % 2 == 0) 2.6.dp.toPx() else 1.8.dp.toPx(),
                                            center = Offset(px, py)
                                        )
                                    }
                                }

                                val p = checkProgress.value.coerceIn(0f, 1f)
                                if (p > 0f) {
                                    val p0 = Offset(cx - radius * 0.36f, cy + radius * 0.02f)
                                    val p1 = Offset(cx - radius * 0.09f, cy + radius * 0.30f)
                                    val p2 = Offset(cx + radius * 0.39f, cy - radius * 0.24f)
                                    val path = Path()
                                    path.moveTo(p0.x, p0.y)
                                    if (p < 0.4f) {
                                        val t = p / 0.4f
                                        path.lineTo(
                                            p0.x + (p1.x - p0.x) * t,
                                            p0.y + (p1.y - p0.y) * t
                                        )
                                    } else {
                                        path.lineTo(p1.x, p1.y)
                                        val t = ((p - 0.4f) / 0.6f).coerceIn(0f, 1f)
                                        path.lineTo(
                                            p1.x + (p2.x - p1.x) * t,
                                            p1.y + (p2.y - p1.y) * t
                                        )
                                    }
                                    drawPath(
                                        path = path,
                                        color = Color.White,
                                        style = Stroke(
                                            width = 4.6.dp.toPx(),
                                            cap = StrokeCap.Round,
                                            join = StrokeJoin.Round
                                        )
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = "پرداخت با موفقیت انجام شد",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = 18.sp
                            ),
                            color = StoreEmeraldLight,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        // Hero Amount Box
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = ObsidianBlack.copy(alpha = 0.72f),
                            border = BorderStroke(1.2.dp, GoldAccent.copy(alpha = 0.48f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp, horizontal = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "مبلغ پرداخت‌شده",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = PersianDateFormatter.formatAmountToman(receipt.amountToman),
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontWeight = FontWeight.Black,
                                        fontSize = 27.sp
                                    ),
                                    color = GoldLight,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.testTag("receipt_amount_text")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                        ) {
                            drawLine(
                                color = GoldAccent.copy(alpha = 0.35f),
                                start = Offset(0f, 1f),
                                end = Offset(size.width, 1f),
                                strokeWidth = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            ReceiptInfoRow(label = "محصول / عنوان", value = receipt.productTitle)
                            ReceiptInfoRow(label = "تاریخ و ساعت", value = receipt.formattedDateTime)
                            ReceiptInfoRow(label = "شماره پیگیری", value = receipt.trackingNumber, highlightValue = true)
                            ReceiptInfoRow(label = "شناسه تراکنش", value = receipt.transactionId)
                            ReceiptInfoRow(label = "روش پرداخت", value = PaymentReceipt.PAYMENT_METHOD_MYKET)
                            ReceiptInfoRow(
                                label = "وضعیت",
                                value = "موفق",
                                valueColor = StoreEmeraldLight
                            )
                            ReceiptInfoRow(label = "توضیحات", value = receipt.description)
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        OutlinedButton(
                            onClick = { replayTrigger++ },
                            border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("btn_receipt_replay")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Replay,
                                contentDescription = null,
                                tint = GoldLight,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "اجرای مجدد انیمیشن",
                                style = MaterialTheme.typography.labelLarge,
                                color = GoldLight
                            )
                        }
                    }
                }

                // Inline Export/Share Status Feedback
                AnimatedVisibility(
                    visible = isExporting || !actionMessage.isNullOrBlank(),
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (actionIsError) ErrorRedLight else CharcoalSurface,
                        border = BorderStroke(
                            1.dp,
                            if (actionIsError) ErrorRed.copy(alpha = 0.7f) else StoreEmeraldAccent.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("receipt_action_status_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isExporting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = GoldLight
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                }
                                Text(
                                    text = if (isExporting) "در حال تولید تصویر رسید…" else actionMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (actionIsError) Color(0xFFFCA5A5) else WarmWhite
                                )
                            }
                            if (!isExporting && !actionMessage.isNullOrBlank()) {
                                IconButton(
                                    onClick = onDismissActionMessage,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "بستن پیام",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Image-only Offline Save & Share Actions
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = CharcoalSurface,
                    border = BorderStroke(1.dp, CharcoalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onSaveImage(receipt) },
                            enabled = !isExporting,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StoreEmeraldAccent,
                                contentColor = ObsidianBlack,
                                disabledContainerColor = DarkGraySurface,
                                disabledContentColor = TextMuted
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("btn_receipt_save_png")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Image,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "ذخیره تصویر رسید در گالری",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold)
                            )
                        }

                        OutlinedButton(
                            onClick = { onShareImage(receipt) },
                            enabled = !isExporting,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("btn_receipt_share")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = null,
                                tint = GoldLight,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "اشتراک‌گذاری تصویر رسید",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = GoldLight
                            )
                        }

                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = "بستن",
                                style = MaterialTheme.typography.labelLarge,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiptInfoRow(
    label: String,
    value: String,
    highlightValue: Boolean = false,
    valueColor: Color = if (highlightValue) GoldLight else WarmWhite
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.padding(end = 10.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (highlightValue) FontWeight.Bold else FontWeight.Medium
            ),
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

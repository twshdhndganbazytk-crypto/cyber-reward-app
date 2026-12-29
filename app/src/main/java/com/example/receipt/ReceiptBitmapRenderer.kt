package com.example.receipt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.example.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 100% offline banking-grade digital receipt image renderer using Android Canvas.
 * Produces crisp high-DPI PNG images strictly for verified real Myket payments.
 */
object ReceiptBitmapRenderer {

    const val DEFAULT_PNG_WIDTH = 1080
    const val DEFAULT_PNG_HEIGHT = 1560

    private const val COLOR_BG_TOP = 0xFF0A0A0C.toInt()
    private const val COLOR_BG_MID = 0xFF101014.toInt()
    private const val COLOR_BG_BOT = 0xFF060608.toInt()
    private const val COLOR_CARD_TOP = 0xFF17171B.toInt()
    private const val COLOR_CARD_BOT = 0xFF0E0E12.toInt()
    private const val COLOR_GOLD = 0xFFD4AF37.toInt()
    private const val COLOR_GOLD_LIGHT = 0xFFE8D5A3.toInt()
    private const val COLOR_EMERALD = 0xFF10B981.toInt()
    private const val COLOR_EMERALD_LIGHT = 0xFF6EE7B7.toInt()
    private const val COLOR_EMERALD_DARK = 0xFF059669.toInt()
    private const val COLOR_WARM_WHITE = 0xFFF5F1E8.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xFFA7A39A.toInt()
    private const val COLOR_HAIRLINE = 0x33D4AF37

    fun loadTypeface(context: Context): Typeface {
        return try {
            ResourcesCompat.getFont(context, R.font.vazirmatn) ?: Typeface.DEFAULT
        } catch (_: Exception) {
            Typeface.DEFAULT
        }
    }

    fun loadLogoBitmap(context: Context): Bitmap? {
        return try {
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_app_trophy)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Renders a crisp luxury official receipt image frame at [progress] in [0f..1f].
     */
    fun renderFrame(
        context: Context,
        receipt: PaymentReceipt,
        progress: Float = 1f,
        width: Int = DEFAULT_PNG_WIDTH,
        height: Int = DEFAULT_PNG_HEIGHT,
        cachedTypeface: Typeface? = null,
        cachedLogo: Bitmap? = null
    ): Bitmap {
        val p = progress.coerceIn(0f, 1f)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = width / 1080f
        val tf = cachedTypeface ?: loadTypeface(context)
        val tfBold = Typeface.create(tf, Typeface.BOLD)
        val logo = cachedLogo ?: loadLogoBitmap(context)

        // 1. Background canvas gradient
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(COLOR_BG_TOP, COLOR_BG_MID, COLOR_BG_BOT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Ambient emerald + gold radial halo behind receipt
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.5f, height * 0.25f, width * 0.58f,
                intArrayOf(
                    Color.argb(68, 16, 185, 129),
                    Color.argb(26, 212, 175, 55),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), haloPaint)

        // 2. Main receipt card bounds
        val enterScale = 0.94f + 0.06f * easeOutCubic((p * 2.2f).coerceIn(0f, 1f))
        canvas.save()
        canvas.scale(enterScale, enterScale, width / 2f, height / 2f)

        val cardMarginX = 64f * scale
        val cardTop = 76f * scale
        val cardBottom = height - 76f * scale
        val cardRect = RectF(cardMarginX, cardTop, width - cardMarginX, cardBottom)
        val cornerRadius = 48f * scale

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(80, 0, 0, 0)
            setShadowLayer(32f * scale, 0f, 14f * scale, Color.argb(140, 0, 0, 0))
        }
        canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, shadowPaint)

        val cardPath = Path().apply {
            addRoundRect(cardRect, cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(cardPath)

        val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                COLOR_CARD_TOP, COLOR_CARD_BOT, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(cardRect, cardFillPaint)

        // Top gold-emerald luxury accent strip
        val topAccentHeight = 14f * scale
        val topAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.top,
                intArrayOf(COLOR_EMERALD_DARK, COLOR_GOLD_LIGHT, COLOR_EMERALD_LIGHT, COLOR_GOLD),
                floatArrayOf(0f, 0.35f, 0.7f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(cardRect.left, cardRect.top, cardRect.right, cardRect.top + topAccentHeight, topAccentPaint)

        // 3. App Logo + App Name Header
        var cursorY = cardRect.top + 68f * scale
        val logoSize = 104f * scale
        val logoRect = RectF(
            cardRect.centerX() - logoSize / 2f,
            cursorY,
            cardRect.centerX() + logoSize / 2f,
            cursorY + logoSize
        )
        if (logo != null) {
            val roundedLogo = getRoundedBitmap(logo, (28f * scale).toInt())
            canvas.drawBitmap(roundedLogo, null, logoRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            if (roundedLogo !== logo) roundedLogo.recycle()
        } else {
            val fallbackCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_GOLD }
            canvas.drawRoundRect(logoRect, 26f * scale, 26f * scale, fallbackCircle)
        }
        val logoBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * scale
            color = Color.argb(190, 212, 175, 55)
        }
        canvas.drawRoundRect(logoRect, 28f * scale, 28f * scale, logoBorder)
        cursorY = logoRect.bottom + 50f * scale

        val appTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_WARM_WHITE
            textSize = 40f * scale
            typeface = tfBold
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("رقابت کن، جایزه ببر", cardRect.centerX(), cursorY, appTitlePaint)
        cursorY += 38f * scale

        val appSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_GOLD_LIGHT
            textSize = 24f * scale
            typeface = tf
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("رسید رسمی پرداخت دیجیتال", cardRect.centerX(), cursorY, appSubPaint)
        cursorY += 74f * scale

        // 4. Emerald Success Checkmark Emblem
        val checkCenterX = cardRect.centerX()
        val checkRadius = 74f * scale
        val checkCenterY = cursorY + checkRadius

        val checkGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                checkCenterX, checkCenterY, checkRadius * 2.0f,
                intArrayOf(
                    Color.argb(105, 16, 185, 129),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(checkCenterX, checkCenterY, checkRadius * 2.0f, checkGlowPaint)

        val ringProgress = easeOutCubic((p * 1.7f).coerceIn(0f, 1f))
        val ringBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(42, 16, 185, 129)
        }
        canvas.drawCircle(checkCenterX, checkCenterY, checkRadius * ringProgress, ringBgPaint)

        val ringArcRect = RectF(
            checkCenterX - checkRadius,
            checkCenterY - checkRadius,
            checkCenterX + checkRadius,
            checkCenterY + checkRadius
        )
        val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8.5f * scale
            strokeCap = Paint.Cap.ROUND
            shader = LinearGradient(
                ringArcRect.left, ringArcRect.top, ringArcRect.right, ringArcRect.bottom,
                COLOR_EMERALD_LIGHT, COLOR_EMERALD_DARK, Shader.TileMode.CLAMP
            )
        }
        canvas.drawArc(ringArcRect, -90f, 360f * ringProgress, false, ringStrokePaint)

        val checkDrawProgress = easeOutCubic(((p - 0.18f) / 0.42f).coerceIn(0f, 1f))
        if (checkDrawProgress > 0f) {
            val checkPath = Path().apply {
                moveTo(checkCenterX - 31f * scale, checkCenterY + 2f * scale)
                lineTo(checkCenterX - 9f * scale, checkCenterY + 25f * scale)
                lineTo(checkCenterX + 35f * scale, checkCenterY - 23f * scale)
            }
            val pm = PathMeasure(checkPath, false)
            val drawnPath = Path()
            pm.getSegment(0f, pm.length * checkDrawProgress, drawnPath, true)
            val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 11.5f * scale
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = COLOR_EMERALD_LIGHT
            }
            canvas.drawPath(drawnPath, checkPaint)
        }

        // Subtle gold/emerald sparkles around emblem
        val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until 6) {
            val angle = (i * (2 * PI / 6)) + (p * PI * 0.65)
            val dist = checkRadius * 1.32f
            val sx = checkCenterX + (cos(angle) * dist).toFloat()
            val sy = checkCenterY + (sin(angle) * dist).toFloat()
            sparklePaint.color = if (i % 2 == 0) {
                Color.argb(180, 232, 213, 163)
            } else {
                Color.argb(170, 110, 231, 183)
            }
            canvas.drawCircle(sx, sy, 4f * scale, sparklePaint)
        }

        cursorY = checkCenterY + checkRadius + 64f * scale

        // 5. Headline
        val headlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_EMERALD_LIGHT
            textSize = 42f * scale
            typeface = tfBold
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("پرداخت با موفقیت انجام شد", cardRect.centerX(), cursorY, headlinePaint)
        cursorY += 66f * scale

        // 6. Hero Amount Box (generous padding so label & Persian digits never clip)
        val amountBoxRect = RectF(
            cardRect.left + 60f * scale,
            cursorY,
            cardRect.right - 60f * scale,
            cursorY + 166f * scale
        )
        val amountBoxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 10, 10, 14)
        }
        canvas.drawRoundRect(amountBoxRect, 28f * scale, 28f * scale, amountBoxFill)
        val amountBoxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * scale
            color = Color.argb(168, 212, 175, 55)
        }
        canvas.drawRoundRect(amountBoxRect, 28f * scale, 28f * scale, amountBoxStroke)

        val amountLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 24f * scale
            typeface = tf
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("مبلغ پرداخت‌شده", cardRect.centerX(), amountBoxRect.top + 50f * scale, amountLabelPaint)

        val amountPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_GOLD_LIGHT
            textSize = 56f * scale
            typeface = tfBold
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            PersianDateFormatter.formatAmountToman(receipt.amountToman),
            cardRect.centerX(),
            amountBoxRect.bottom - 38f * scale,
            amountPaint
        )

        cursorY = amountBoxRect.bottom + 56f * scale

        // Perforated dashed ticket divider
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HAIRLINE
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * scale
            pathEffect = DashPathEffect(floatArrayOf(12f * scale, 10f * scale), 0f)
        }
        canvas.drawLine(cardRect.left + 44f * scale, cursorY, cardRect.right - 44f * scale, cursorY, dashPaint)
        cursorY += 58f * scale

        // 7. Official Payment Details Rows (RTL: label on right, value on left)
        val rows = listOf(
            "محصول" to receipt.productTitle,
            "تاریخ و ساعت" to receipt.formattedDateTime,
            "شماره پیگیری" to receipt.trackingNumber.ifBlank { "—" },
            "شناسه تراکنش" to receipt.transactionId.ifBlank { "—" },
            "روش پرداخت" to PaymentReceipt.PAYMENT_METHOD_MYKET,
            "وضعیت" to "موفق",
            "توضیحات پرداخت" to receipt.description.ifBlank { receipt.productTitle }
        )

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 25f * scale
            typeface = tf
            textAlign = Paint.Align.RIGHT
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_WARM_WHITE
            textSize = 24f * scale
            typeface = tfBold
            textAlign = Paint.Align.LEFT
        }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, 255, 255, 255)
            strokeWidth = 1.5f * scale
        }

        val rowLeft = cardRect.left + 60f * scale
        val rowRight = cardRect.right - 60f * scale
        val maxValueWidth = (rowRight - rowLeft) * 0.62f

        rows.forEachIndexed { idx, (label, rawValue) ->
            valuePaint.color = if (label == "وضعیت") COLOR_EMERALD_LIGHT else COLOR_WARM_WHITE
            canvas.drawText(label, rowRight, cursorY, labelPaint)

            if (label == "توضیحات پرداخت") {
                val lines = wrapText(rawValue, valuePaint, maxValueWidth, maxLines = 2)
                lines.forEachIndexed { lineIdx, line ->
                    canvas.drawText(line, rowLeft, cursorY + lineIdx * 34f * scale, valuePaint)
                }
                cursorY += (lines.size - 1) * 34f * scale
            } else {
                val displayVal = ellipsizeText(rawValue, valuePaint, maxValueWidth)
                canvas.drawText(displayVal, rowLeft, cursorY, valuePaint)
            }

            if (idx < rows.lastIndex) {
                val lineY = cursorY + 26f * scale
                canvas.drawLine(rowLeft, lineY, rowRight, lineY, dividerPaint)
            }
            cursorY += 72f * scale
        }

        // 8. Footer authenticity seal
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 21f * scale
            typeface = tf
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "صادرشده از درگاه رسمی مایکت • رقابت کن، جایزه ببر",
            cardRect.centerX(),
            cardRect.bottom - 42f * scale,
            footerPaint
        )

        canvas.restore() // end card clip

        // Card outer gold-emerald border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * scale
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                intArrayOf(COLOR_GOLD_LIGHT, Color.argb(120, 212, 175, 55), COLOR_EMERALD),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, borderPaint)

        canvas.restore()
        return bitmap
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        if (paint.measureText(text) <= maxWidth) return listOf(text)
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var current = ""
        for (i in words.indices) {
            val word = words[i]
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                if (current.isNotEmpty()) lines.add(current)
                if (lines.size == maxLines - 1) {
                    val rest = words.subList(i, words.size).joinToString(" ")
                    lines.add(ellipsizeText(rest, paint, maxWidth))
                    return lines
                }
                current = word
            }
        }
        if (current.isNotEmpty() && lines.size < maxLines) {
            lines.add(ellipsizeText(current, paint, maxWidth))
        }
        return if (lines.isEmpty()) listOf(ellipsizeText(text, paint, maxWidth)) else lines.take(maxLines)
    }

    private fun ellipsizeText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 3 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }

    private fun getRoundedBitmap(src: Bitmap, radiusPx: Int): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, src.width, src.height)
        c.drawRoundRect(RectF(rect), radiusPx.toFloat(), radiusPx.toFloat(), paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(src, rect, rect, paint)
        return out
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }
}

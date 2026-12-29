package com.example.receipt

import java.util.Calendar
import java.util.TimeZone

/**
 * Pure domain model for a locally stored digital payment receipt.
 * Real receipts are created strictly after verified payment confirmation.
 * Sandbox receipts carry isTest = true and display «آزمایشی - فاقد اعتبار مالی».
 */
data class PaymentReceipt(
    val receiptId: String,
    val userId: String,
    val productId: String,
    val productTitle: String,
    val productType: String,
    val amountToman: Long,
    val trackingNumber: String,
    val transactionId: String,
    val description: String,
    val paymentMethod: String,
    val paidAtMs: Long,
    val isTest: Boolean = false,
    val multiplierApplied: Int = 1,
    val pointsAwarded: Int = 0,
    val statusLabel: String = if (isTest) "آزمایشی - فاقد اعتبار مالی" else "موفق"
) {
    val formattedDateTime: String
        get() = PersianDateFormatter.formatJalaliDateTime(paidAtMs)

    val formattedDateOnly: String
        get() = PersianDateFormatter.formatJalaliDate(paidAtMs)

    val formattedTimeOnly: String
        get() = PersianDateFormatter.formatTime(paidAtMs)

    val isRealReceipt: Boolean
        get() = !isTest

    companion object {
        const val TEST_BADGE_LABEL = "آزمایشی - فاقد اعتبار مالی"
        const val PAYMENT_METHOD_MYKET = "درگاه رسمی مایکت"
        const val PAYMENT_METHOD_SANDBOX = "پرداخت آزمایشی (Sandbox)"
    }
}

/**
 * Offline Gregorian-to-Jalali (Solar Hijri) date & time formatter using Iran Standard Time (IRST).
 * Zero network or third-party dependencies.
 */
object PersianDateFormatter {

    private val iranTimeZone: TimeZone = TimeZone.getTimeZone("Asia/Tehran")

    fun formatJalaliDateTime(epochMs: Long): String {
        return "${formatJalaliDate(epochMs)} — ${formatTime(epochMs)}"
    }

    fun formatJalaliDate(epochMs: Long): String {
        val cal = Calendar.getInstance(iranTimeZone).apply { timeInMillis = epochMs }
        val gy = cal.get(Calendar.YEAR)
        val gm = cal.get(Calendar.MONTH) + 1
        val gd = cal.get(Calendar.DAY_OF_MONTH)
        val (jy, jm, jd) = gregorianToJalali(gy, gm, gd)
        val raw = "%04d/%02d/%02d".format(jy, jm, jd)
        return toPersianDigits(raw)
    }

    fun formatTime(epochMs: Long): String {
        val cal = Calendar.getInstance(iranTimeZone).apply { timeInMillis = epochMs }
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        val s = cal.get(Calendar.SECOND)
        val raw = "%02d:%02d:%02d".format(h, m, s)
        return toPersianDigits(raw)
    }

    fun formatAmountToman(amount: Long): String {
        val grouped = "%,d".format(amount).replace(',', '٬')
        return "${toPersianDigits(grouped)} تومان"
    }

    fun toPersianDigits(input: String): String {
        val map = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(map[ch - '0'])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Standard Borkowski Gregorian -> Jalali conversion algorithm.
     */
    fun gregorianToJalali(gy: Int, gm: Int, gd: Int): Triple<Int, Int, Int> {
        val gdm = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
        val gy2 = if (gm > 2) gy + 1 else gy
        var days = 355666 + (365 * gy) + ((gy2 + 3) / 4) - ((gy2 + 99) / 100) +
            ((gy2 + 399) / 400) + gd + gdm[gm - 1]
        var jy = -1595 + (33 * (days / 12053))
        days %= 12053
        jy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            jy += (days - 1) / 365
            days = (days - 1) % 365
        }
        val jm: Int
        val jd: Int
        if (days < 186) {
            jm = 1 + (days / 31)
            jd = 1 + (days % 31)
        } else {
            jm = 7 + ((days - 186) / 30)
            jd = 1 + ((days - 186) % 30)
        }
        return Triple(jy, jm, jd)
    }
}

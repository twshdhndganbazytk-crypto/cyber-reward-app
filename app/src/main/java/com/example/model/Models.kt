package com.example.model

/**
 * User account model
 */
data class User(
    val id: String,
    val firstName: String,
    val lastName: String,
    val phoneNumber: String,
    val totalScore: Int = 0,
    val token: String = "",
    val registeredAt: Long = System.currentTimeMillis(),
    val panelType: String = "free",
    val multiplier: Int = 1,
    val notificationsEnabled: Boolean = true
) {
    val fullName: String
        get() = "$firstName $lastName".trim()

    val isAdmin: Boolean
        get() = panelType.equals("admin", ignoreCase = true)

    val maskedName: String
        get() = fullName

    val maskedPhone: String
        get() = if (phoneNumber.length >= 11) {
            "${phoneNumber.substring(0, 4)}***${phoneNumber.substring(7)}"
        } else phoneNumber
}

/**
 * Status of each of the 50 ad squares
 */
enum class SquareStatus {
    READY,        // آماده مشاهده تبلیغ
    LOADING,      // در حال بارگذاری
    PLAYING,      // در حال پخش
    PENDING_SYNC, // دیده‌شده، در انتظار ارسال دسته‌ای به سرور
    COMPLETED,    // تکمیل شده و ثبت‌شده روی سرور (۱ امتیاز)
    FAILED        // ناموفق / تلاش مجدد
}

data class BatchAdSubmitResult(
    val acceptedCount: Int,
    val skippedCount: Int,
    val awardedPoints: Int,
    val newTotalScore: Int,
    val message: String
)

/**
 * Represents one of the 50 reward ad squares
 */
data class AdSquare(
    val squareNumber: Int, // 1 to 50
    val status: SquareStatus = SquareStatus.READY,
    val completedAt: Long? = null,
    val cycleId: String = "",
    val pointsAwarded: Int = if (status == SquareStatus.COMPLETED) 1 else 0
)

/**
 * 24-hour cycle state managed by the server
 */
data class DailyCycle(
    val cycleId: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val completedSquaresCount: Int = 0,
    val totalSquares: Int = 100
) {
    val remainingMs: Long
        get() = (endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L)

    val isExpired: Boolean
        get() = System.currentTimeMillis() >= endTimeMs
}

/**
 * Leaderboard entry
 */
data class LeaderboardEntry(
    val rank: Int,
    val userId: String,
    val displayName: String,
    val totalScore: Int,
    val isCurrentUser: Boolean = false,
    val adsCompletedToday: Int = 0
)

/**
 * Real competition prize
 */
data class Prize(
    val id: String,
    val rankRequired: String,
    val title: String,
    val description: String,
    val prizeValue: String,
    val drawDatePersian: String,
    val minPointsToQualify: Int,
    val iconName: String = "trophy"
)

/**
 * Audit log of each ad session for anti-cheat verification
 */
data class AdSession(
    val sessionId: String,
    val userId: String,
    val squareNumber: Int,
    val cycleId: String,
    val timestamp: Long,
    val durationSeconds: Int,
    val status: String,
    val rewardNonce: String
)

/**
 * Information regarding the active or past competition round
 */
data class CompetitionInfo(
    val id: String,
    val competitionNumber: Int,
    val title: String,
    val status: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val totalParticipants: Int = 0,
    val totalScore: Int = 0
)

/**
 * Announcement banner displayed at the top of the Home Screen
 */
data class HomeAnnouncement(
    val id: String,
    val title: String,
    val content: String,
    val type: String = "ANNOUNCEMENT",
    val isActive: Boolean = true,
    val competitionId: String? = null,
    val competitionTitle: String? = null,
    val startsAtMs: Long? = null,
    val endsAtMs: Long? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val bgColor: String = "#10B981",
    val textColor: String = "#FFFFFF",
    val isMarquee: Boolean = true
) {
    val remainingMs: Long?
        get() = endsAtMs?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) }

    val isEnded: Boolean
        get() = endsAtMs?.let { System.currentTimeMillis() >= it } ?: false
}

/**
 * Support Ticket Category representation
 */
enum class SupportCategory(val key: String, val titlePersian: String) {
    SCORES("SCORES", "امتیازها"),
    ADS("ADS", "تبلیغات"),
    PRIZES("PRIZES", "جوایز"),
    MEMBERSHIP("MEMBERSHIP", "عضویت و پلن‌ها"),
    PURCHASE("PURCHASE", "خرید و پرداخت"),
    LOGIN("LOGIN", "ورود و حساب کاربری"),
    OTHER("OTHER", "سایر موارد");

    companion object {
        fun fromKey(key: String): SupportCategory {
            return entries.find { it.key.equals(key, ignoreCase = true) } ?: OTHER
        }
    }
}

/**
 * Support Ticket Status
 */
enum class SupportStatus(val key: String, val titlePersian: String) {
    NEW("NEW", "جدید / در انتظار پاسخ"),
    IN_PROGRESS("IN_PROGRESS", "در حال بررسی"),
    ANSWERED("ANSWERED", "پاسخ داده شد"),
    CLOSED("CLOSED", "بسته شده");

    companion object {
        fun fromKey(key: String): SupportStatus {
            return entries.find { it.key.equals(key, ignoreCase = true) } ?: NEW
        }
    }
}

/**
 * Support ticket created by user
 */
data class SupportTicket(
    val id: String,
    val trackingCode: String,
    val subject: String,
    val category: String = "OTHER",
    val status: String = "NEW",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val lastMessageAtMs: Long = System.currentTimeMillis(),
    val lastMessage: String = "",
    val lastSenderType: String = "USER"
) {
    val categoryEnum: SupportCategory
        get() = SupportCategory.fromKey(category)

    val statusEnum: SupportStatus
        get() = SupportStatus.fromKey(status)

    val isClosed: Boolean
        get() = status.equals("CLOSED", ignoreCase = true)
}

/**
 * Individual message in a support ticket thread
 */
data class SupportMessage(
    val id: String,
    val ticketId: String,
    val senderType: String, // "USER" or "ADMIN"
    val senderId: String,
    val senderName: String,
    val messageText: String,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val isAdmin: Boolean
        get() = senderType.equals("ADMIN", ignoreCase = true)
}

/**
 * Reward item model for independent Prizes Service
 */
data class RewardItem(
    val id: String,
    val title: String,
    val description: String = "",
    val categoryId: String? = null,
    val categoryName: String? = null,
    val costPoints: Int,
    val stockQuantity: Int = 0,
    val imageUrl: String = "",
    val isFeatured: Boolean = false,
    val isActive: Boolean = true,
    val sortOrder: Int = 0
)

/**
 * Reward category model
 */
data class RewardCategoryItem(
    val id: String,
    val name: String,
    val slug: String,
    val icon: String = "gift",
    val sortOrder: Int = 0,
    val isActive: Boolean = true
)

/**
 * Reward appearance customization model
 */
data class RewardAppearanceConfig(
    val id: String = "default",
    val heroTitle: String = "جایزه ویژه دوره جاری",
    val heroSubtitle: String = "هدیه اختصاصی این دوره برای برترین‌های باشگاه رقابت و شرکت‌کنندگان فعال",
    val heroBannerUrl: String = "",
    val primaryColor: String = "#D4AF37",
    val termsText: String = "این بخش صرفاً برای معرفی جایزه دوره بوده و اهدای هدیه بدون کسر امتیاز انجام می‌شود.",
    val isActive: Boolean = true
)

/**
 * User reward claim model
 */
data class RewardClaimRecord(
    val id: String,
    val trackingCode: String,
    val userId: String,
    val rewardId: String,
    val rewardTitle: String = "",
    val rewardImage: String = "",
    val costPoints: Int,
    val status: String = "PENDING",
    val recipientName: String = "",
    val phone: String = "",
    val shippingAddress: String = "",
    val trackingNumber: String = "",
    val adminNotes: String = "",
    val createdAt: String = ""
)

/**
 * Verified store purchase record persisted in Room for offline viewing
 */
data class PurchaseHistoryRecord(
    val purchaseId: String,
    val userId: String,
    val productId: String,
    val productTitle: String,
    val productType: String,
    val amountToman: Long,
    val unitsGranted: Int = 0,
    val orderId: String = "",
    val status: String = "SUCCESS",
    val createdAt: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * Dynamic store package for instant square unlocking and VIP status
 */
data class StoreProduct(
    val id: String,
    val title: String,
    val description: String,
    val productType: String, // "SQUARE_UNLOCK" or "ACCOUNT_UPGRADE"
    val unitsGranted: Int,
    val priceToman: Long,
    val myketSku: String,
    val badge: String = "",
    val isActive: Boolean = true,
    val isReadyInMyket: Boolean = false,
    val sortOrder: Int = 0
)

/**
 * User persistent store assets (credits and VIP status)
 */
data class UserEntitlements(
    val instantUnlockCredits: Int = 0,
    val isVip: Boolean = false,
    val totalPurchasedToman: Long = 0,
    val accountTier: String = "NORMAL",
    val multiplier: Int = 1
)

/**
 * Data payload for high-trust luxury purchase success dialog
 */
data class PurchaseSuccessModalData(
    val productTitle: String,
    val unitsOrMultiplierText: String,
    val priceToman: Long,
    val orderId: String = ""
)

/**
 * Login notification configuration (Frosted Glass message for Irancell users)
 */
data class LoginNotificationConfig(
    val id: String = "default",
    val isVisible: Boolean = true,
    val badgeText: String = "سرویس اختصاصی مشترکان ایرانسل",
    val badgeIcon: String = "verified",
    val mainTitle: String = "باشگاه اختصاصی مشترکان ارجمند ایرانسل",
    val mainDescription: String = "این سامانه منحصراً برای حضور، رقابت و بهره‌مندی مشترکان گرامی و همراهان وفادار اپراتور ایرانسل طراحی شده است.",
    val warningIsVisible: Boolean = true,
    val warningTitle: String = "نکته مهم: اتصال با اینترنت همراه ایرانسل",
    val warningDescription: String = "لطفاً پیش از ورود، وای‌فای و فیلترشکن را خاموش کرده و با اینترنت سیم‌کارت ایرانسل متصل شوید.",
    val warningIcon: String = "signal_cellular_alt",
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Clickable promotional image ad banner managed dynamically from Admin Panel.
 */
data class PromoAdBanner(
    val id: String,
    val title: String,
    val imageUrl: String,
    val targetUrl: String,
    val linkOpenMode: String = "external", // "external" or "internal"
    val isActive: Boolean = true,
    val startAtMs: Long? = null,
    val endAtMs: Long? = null,
    val displayOrder: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val placements: List<String> = listOf("home")
) {
    fun isCurrentlyDisplayable(nowMs: Long = System.currentTimeMillis(), placement: String? = null): Boolean {
        if (!isActive) return false
        if (imageUrl.isBlank()) return false
        if (!PromoBannerUrlValidator.isSafeHttpUrl(targetUrl)) return false
        if (startAtMs != null && startAtMs > nowMs) return false
        if (endAtMs != null && endAtMs <= nowMs) return false
        if (placement != null && placements.isNotEmpty() && !placements.contains(placement)) return false
        return true
    }
}

object PromoBannerUrlValidator {
    fun isSafeHttpUrl(rawUrl: String?): Boolean {
        return normalizeSafeHttpUrl(rawUrl) != null
    }

    fun normalizeSafeHttpUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
        return try {
            val uri = java.net.URI(trimmed)
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.trim().orEmpty()
            if (host.length < 2) return null
            if (!uri.userInfo.isNullOrEmpty()) return null
            uri.toASCIIString()
        } catch (_: Exception) {
            null
        }
    }

    fun filterAndSortActive(
        banners: List<PromoAdBanner>,
        nowMs: Long = System.currentTimeMillis(),
        placement: String? = null
    ): List<PromoAdBanner> {
        return banners
            .filter { it.isCurrentlyDisplayable(nowMs, placement) }
            .sortedWith(compareBy<PromoAdBanner> { it.displayOrder }.thenByDescending { it.updatedAtMs })
    }
}

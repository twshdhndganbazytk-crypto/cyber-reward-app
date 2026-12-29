package com.example.viewmodel

import com.example.model.AdSquare
import com.example.model.DailyCycle
import com.example.model.LeaderboardEntry
import com.example.model.Prize
import com.example.model.SquareStatus
import com.example.model.User

enum class AppScreen {
    AUTH,
    SQUARES,
    LEADERBOARD,
    PRIZES,
    PROFILE,
    MEMBERSHIP,
    SUPPORT,
    GUIDE,
    RECEIPTS
}

enum class AuthMode {
    DIRECT, // Server-validated direct login without SMS
    OTP     // SMS OTP login
}

data class AuthUiState(
    val firstName: String = "",
    val lastName: String = "",
    val phoneNumber: String = "",
    val password: String = "",
    val authMode: AuthMode = AuthMode.DIRECT,
    val otpCode: String = "",
    val isOtpSent: Boolean = false,
    val otpCountdown: Int = 120,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val simulatedSentOtp: String? = null
)

data class MainUiState(
    val currentScreen: AppScreen = AppScreen.AUTH,
    val currentUser: User? = null,
    val dailyCycle: DailyCycle? = null,
    val squares: List<AdSquare> = (1..100).map { AdSquare(squareNumber = it, status = SquareStatus.READY) },
    val leaderboard: List<LeaderboardEntry> = emptyList(),
    val isLeaderboardLoading: Boolean = false,
    val leaderboardErrorMessage: String? = null,
    val leaderboardErrorCode: Int? = null,
    val prizes: List<Prize> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    // Ad Playback
    val activePlayingSquare: Int? = null,
    val failedAdSquareNumber: Int? = null,
    val canRetryFailedAd: Boolean = false,
    // Celebratory reward dialog
    val awardedPointsModal: Int? = null,
    // Membership panels & Store (Myket IAB)
    val panels: List<org.json.JSONObject> = emptyList(),
    val userMembership: org.json.JSONObject? = null,
    val isMembershipLoading: Boolean = false,
    val storeProducts: List<com.example.model.StoreProduct> = emptyList(),
    val purchasingProductId: String? = null,
    val failedPurchaseProduct: com.example.model.StoreProduct? = null,
    val canRetryPurchase: Boolean = false,
    val purchaseMessageTone: com.example.ui.components.FeedbackTone? = null,
    // Active Competition
    val activeCompetition: com.example.model.CompetitionInfo? = null,
    // Active Home Announcement
    val activeAnnouncement: com.example.model.HomeAnnouncement? = null,
    // Active Clickable Promotional Ad Banners
    val promoAdBanners: List<com.example.model.PromoAdBanner> = emptyList(),
    val promoAdBannersClockOffsetMs: Long = 0L,
    // Rewards Service State
    val rewardCategories: List<com.example.model.RewardCategoryItem> = emptyList(),
    val rewardAppearance: com.example.model.RewardAppearanceConfig = com.example.model.RewardAppearanceConfig(),
    val rewardItems: List<com.example.model.RewardItem> = emptyList(),
    val userClaimsHistory: List<com.example.model.RewardClaimRecord> = emptyList(),
    val isClaimsHistoryOffline: Boolean = false,
    val selectedCategorySlug: String? = null,
    val isRewardsLoading: Boolean = false,
    val rewardsErrorMessage: String? = null,
    val claimSuccessMessage: String? = null,
    val claimingRewardId: String? = null,
    // Feedback State
    val showFeedbackDialog: Boolean = false,
    val isSubmittingFeedback: Boolean = false,
    val feedbackSuccessMessage: String? = null,
    // Login Notification State
    val loginNotification: com.example.model.LoginNotificationConfig = com.example.model.LoginNotificationConfig(),
    // Batched Squares Sync (saves server quota)
    val pendingSyncCount: Int = 0,
    val hasCompletedFirstBatchSync: Boolean = false,
    val isSubmittingPendingBatch: Boolean = false,
    // Developer & Sandbox Mode
    val isTestAdsEnabled: Boolean = false,
    // Digital Payment Receipts (100% offline Room) & Sandbox Payment Mode
    val activeReceipt: com.example.receipt.PaymentReceipt? = null,
    val paymentReceipts: List<com.example.receipt.PaymentReceipt> = emptyList(),
    val activePaymentMode: com.example.billing.PaymentMode = com.example.billing.PaymentMode.MYKET_MODE,
    val isExportingReceipt: Boolean = false,
    val receiptActionMessage: String? = null,
    val receiptActionIsError: Boolean = false
)


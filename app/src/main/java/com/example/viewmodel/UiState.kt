package com.example.viewmodel

import com.example.model.AdSquare
import com.example.model.DailyCycle
import com.example.model.LeaderboardEntry
import com.example.model.Prize
import com.example.model.SquareStatus
import com.example.model.User

enum class AppScreen {
    AUTH,
    HOME,
    SQUARES,
    LEADERBOARD,
    PRIZES,
    PROFILE,
    MEMBERSHIP,
    SUPPORT,
    STORE
}

enum class AuthMode {
    DIRECT, // Server-validated direct login without SMS
    OTP     // SMS OTP login
}

data class AuthUiState(
    val firstName: String = "",
    val lastName: String = "",
    val phoneNumber: String = "",
    val password: String = "2026",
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
    // Celebratory reward dialog
    val awardedPointsModal: Int? = null,
    // Membership panels
    val panels: List<org.json.JSONObject> = emptyList(),
    val userMembership: org.json.JSONObject? = null,
    val isMembershipLoading: Boolean = false,
    // Active Competition
    val activeCompetition: com.example.model.CompetitionInfo? = null,
    // Active Home Announcement
    val activeAnnouncement: com.example.model.HomeAnnouncement? = null,
    // Active Clickable Promotional Ad Banners
    val promoAdBanners: List<com.example.model.PromoAdBanner> = emptyList(),
    val promoAdBannersClockOffsetMs: Long = 0L,
    // Support System State
    val supportTickets: List<com.example.model.SupportTicket> = emptyList(),
    val activeSupportTicket: com.example.model.SupportTicket? = null,
    val activeTicketMessages: List<com.example.model.SupportMessage> = emptyList(),
    val isSupportLoading: Boolean = false,
    val isSendingTicketMessage: Boolean = false,
    val supportErrorMessage: String? = null,
    val supportSuccessMessage: String? = null,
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
    // Store State
    val storeProducts: List<com.example.model.StoreProduct> = emptyList(),
    val userEntitlements: com.example.model.UserEntitlements = com.example.model.UserEntitlements(),
    val purchaseHistory: List<com.example.model.PurchaseHistoryRecord> = emptyList(),
    val isPurchaseHistoryOffline: Boolean = false,
    val isStoreLoading: Boolean = false,
    val storeErrorMessage: String? = null,
    val purchaseSuccessModal: com.example.model.PurchaseSuccessModalData? = null,
    // Feedback State
    val showFeedbackDialog: Boolean = false,
    val isSubmittingFeedback: Boolean = false,
    val feedbackSuccessMessage: String? = null,
    // Login Notification State
    val loginNotification: com.example.model.LoginNotificationConfig = com.example.model.LoginNotificationConfig(),
    // Developer & Sandbox Mode
    val isTestAdsEnabled: Boolean = false
)


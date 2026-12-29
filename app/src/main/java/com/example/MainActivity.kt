package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.PromoBannerUrlValidator
import com.example.ui.components.AppBottomNavigation
import com.example.ui.components.ExperienceFeedbackDialog
import com.example.ui.components.FeedbackTone
import com.example.ui.components.InAppBannerBrowserDialog
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.RewardCelebrationModal
import com.example.ui.components.isNetworkAvailable
import com.example.ui.components.toPersianDigits
import com.example.ui.screens.*
import com.example.ui.theme.*
import com.example.viewmodel.AppScreen
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        setContent {
            MyApplicationTheme {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                    ) { _ -> }
                    LaunchedEffect(Unit) {
                        launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                val viewModel: MainViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsState()
                val authState by viewModel.authUiState.collectAsState()

                var showLaunchOverlay by remember { mutableStateOf(true) }
                var inAppBrowserUrl by remember { mutableStateOf<String?>(null) }
                val openExternalSafeUrl: (String) -> Unit = { rawUrl ->
                    val safeUrl = PromoBannerUrlValidator.normalizeSafeHttpUrl(rawUrl)
                    if (safeUrl != null) {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(intent)
                        } catch (_: Exception) {
                            viewModel.showErrorMessage("مرورگری برای باز کردن این لینک در دستگاه یافت نشد.")
                        }
                    }
                }
                LaunchedEffect(Unit) {
                    delay(550)
                    showLaunchOverlay = false
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = ObsidianBlack
                ) {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        containerColor = Color.Transparent,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0)
                    ) { _ ->
                        Box(modifier = Modifier.fillMaxSize()) {
                            Crossfade(
                                targetState = uiState.currentScreen,
                                animationSpec = tween(durationMillis = 220),
                                label = "screen_crossfade",
                                modifier = Modifier.fillMaxSize()
                            ) { screen ->
                                when (screen) {
                                    AppScreen.AUTH -> {
                                        AuthScreen(
                                            state = authState,
                                            loginNotification = uiState.loginNotification,
                                            onFirstNameChange = { viewModel.onFirstNameChange(it) },
                                            onLastNameChange = { viewModel.onLastNameChange(it) },
                                            onPhoneChange = { viewModel.onPhoneNumberChange(it) },
                                            onPasswordChange = { viewModel.onPasswordChange(it) },
                                            onAuthModeChange = { viewModel.onAuthModeChange(it) },
                                            onDirectLogin = { viewModel.loginOrRegister() },
                                            onOtpChange = { viewModel.onOtpCodeChange(it) },
                                            onRequestOtp = { viewModel.requestOtp() },
                                            onVerifyOtp = { viewModel.verifyOtpAndSubmit() },
                                            onDismissMessage = { viewModel.clearAuthMessages() }
                                        )
                                    }
                                    AppScreen.SQUARES -> {
                                        SquaresScreen(
                                            squares = uiState.squares,
                                            cycle = uiState.dailyCycle,
                                            announcement = uiState.activeAnnouncement,
                                            promoAdBanners = uiState.promoAdBanners,
                                            promoAdBannersClockOffsetMs = uiState.promoAdBannersClockOffsetMs,
                                            pendingSyncCount = uiState.pendingSyncCount,
                                            hasCompletedFirstBatchSync = uiState.hasCompletedFirstBatchSync,
                                            isSubmittingPendingBatch = uiState.isSubmittingPendingBatch,
                                            infoMessage = uiState.infoMessage,
                                            onSubmitPendingSquares = { viewModel.submitPendingSquares() },
                                            onBack = null,
                                            onPromoBannerVisible = { bannerId ->
                                                viewModel.onPromoBannerVisible(bannerId, "squares")
                                            },
                                            onPromoBannerClick = { banner ->
                                                viewModel.onPromoBannerClick(banner, "squares") { safeUrl, linkMode ->
                                                    if (linkMode == "internal") {
                                                        inAppBrowserUrl = safeUrl
                                                    } else {
                                                        openExternalSafeUrl(safeUrl)
                                                    }
                                                }
                                            },
                                            errorMessage = uiState.errorMessage,
                                            canRetryFailedAd = uiState.canRetryFailedAd,
                                            onRetryFailedAd = { act -> viewModel.retryFailedSquare(act) },
                                            onDismissError = { viewModel.clearMessages() },
                                            onSquareClick = { act, square -> viewModel.onSquareClicked(act, square) }
                                        )
                                    }
                                    AppScreen.LEADERBOARD -> {
                                        LeaderboardScreen(
                                            uiState = uiState,
                                            promoAdBanners = uiState.promoAdBanners,
                                            promoAdBannersClockOffsetMs = uiState.promoAdBannersClockOffsetMs,
                                            onPromoBannerVisible = { bannerId ->
                                                viewModel.onPromoBannerVisible(bannerId, "leaderboard")
                                            },
                                            onPromoBannerClick = { banner ->
                                                viewModel.onPromoBannerClick(banner, "leaderboard") { safeUrl, linkMode ->
                                                    if (linkMode == "internal") {
                                                        inAppBrowserUrl = safeUrl
                                                    } else {
                                                        openExternalSafeUrl(safeUrl)
                                                    }
                                                }
                                            },
                                            onRefresh = { viewModel.loadLeaderboard() },
                                            onBack = { viewModel.navigateTo(AppScreen.SQUARES) }
                                        )
                                    }
                                    AppScreen.PRIZES -> {
                                        PrizesScreen(
                                            viewModel = viewModel,
                                            uiState = uiState,
                                            onBack = { viewModel.navigateTo(AppScreen.SQUARES) }
                                        )
                                    }
                                    AppScreen.PROFILE -> {
                                        uiState.currentUser?.let { user ->
                                            ProfileScreen(
                                                user = user,
                                                activeCompetition = uiState.activeCompetition,
                                                promoAdBanners = uiState.promoAdBanners,
                                                promoAdBannersClockOffsetMs = uiState.promoAdBannersClockOffsetMs,
                                                onPromoBannerVisible = { bannerId ->
                                                    viewModel.onPromoBannerVisible(bannerId, "profile")
                                                },
                                                onPromoBannerClick = { banner ->
                                                    viewModel.onPromoBannerClick(banner, "profile") { safeUrl, linkMode ->
                                                        if (linkMode == "internal") {
                                                            inAppBrowserUrl = safeUrl
                                                        } else {
                                                            openExternalSafeUrl(safeUrl)
                                                        }
                                                    }
                                                },
                                                onLogout = { viewModel.logout() },
                                                onNavigateToSupport = { viewModel.navigateTo(AppScreen.SUPPORT) },
                                                onNavigateToMembership = { viewModel.navigateTo(AppScreen.MEMBERSHIP) },
                                                onNavigateToGuide = { viewModel.navigateTo(AppScreen.GUIDE) },
                                                onNavigateToReceipts = { viewModel.navigateTo(AppScreen.RECEIPTS) },
                                                onBack = { viewModel.navigateTo(AppScreen.SQUARES) },
                                                isTestAdsEnabled = uiState.isTestAdsEnabled,
                                                onToggleTestAds = { enabled -> viewModel.toggleTestAds(enabled) },
                                                onToggleNotifications = { enabled -> viewModel.toggleNotificationPreference(enabled) }
                                            )
                                        }
                                    }
                                    AppScreen.MEMBERSHIP -> {
                                        MembershipScreen(
                                            panels = uiState.panels,
                                            userMembership = uiState.userMembership,
                                            isLoading = uiState.isMembershipLoading,
                                            cycle = uiState.dailyCycle,
                                            errorMessage = uiState.errorMessage,
                                            infoMessage = uiState.infoMessage,
                                            onRefresh = { viewModel.loadMembershipData() },
                                            onDismissMessage = { viewModel.clearMessages() },
                                            onBack = { viewModel.navigateTo(AppScreen.SQUARES) },
                                            storeProducts = uiState.storeProducts,
                                            purchasingProductId = uiState.purchasingProductId,
                                            userPanelType = uiState.currentUser?.panelType,
                                            userMultiplier = uiState.currentUser?.multiplier,
                                            canRetryPurchase = uiState.canRetryPurchase,
                                            purchaseMessageTone = uiState.purchaseMessageTone,
                                            onRetryPurchase = {
                                                viewModel.retryFailedPurchase(this@MainActivity)
                                            },
                                            onPurchaseProduct = { product ->
                                                viewModel.purchaseStoreProduct(this@MainActivity, product)
                                            },
                                            onOpenReceipts = { viewModel.navigateTo(AppScreen.RECEIPTS) }
                                        )
                                    }
                                    AppScreen.SUPPORT -> {
                                        SupportScreen(
                                            onBackToHome = { viewModel.navigateTo(AppScreen.PROFILE) }
                                        )
                                    }
                                    AppScreen.GUIDE -> {
                                        AppGuideScreen(
                                            onBack = { viewModel.navigateTo(AppScreen.PROFILE) }
                                        )
                                    }
                                    AppScreen.RECEIPTS -> {
                                        ReceiptsHistoryScreen(
                                            receipts = uiState.paymentReceipts,
                                            isExporting = uiState.isExportingReceipt,
                                            actionMessage = uiState.receiptActionMessage,
                                            actionIsError = uiState.receiptActionIsError,
                                            onDismissActionMessage = { viewModel.clearReceiptActionMessage() },
                                            onViewReceipt = { receipt -> viewModel.openReceipt(receipt) },
                                            onSaveReceiptImage = { receipt ->
                                                viewModel.saveReceiptToGallery(receipt)
                                            },
                                            onShareReceiptImage = { receipt ->
                                                viewModel.shareReceipt(receipt) { chooserIntent ->
                                                    try {
                                                        startActivity(chooserIntent)
                                                    } catch (_: android.content.ActivityNotFoundException) {
                                                        viewModel.showErrorMessage("برنامه‌ای برای اشتراک‌گذاری این تصویر یافت نشد.")
                                                    }
                                                }
                                            },
                                            onBack = { viewModel.navigateTo(AppScreen.PROFILE) }
                                        )
                                    }
                                }
                            }

                            // Floating Bottom Navigation Dock
                            val density = LocalDensity.current
                            val isImeVisible = WindowInsets.ime.getBottom(density) > 0
                            if (uiState.currentScreen != AppScreen.AUTH && !isImeVisible) {
                                Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                                    AppBottomNavigation(
                                        currentScreen = uiState.currentScreen,
                                        onScreenSelected = { screen ->
                                            val isOfflineLeaderboard =
                                                screen == AppScreen.LEADERBOARD && !isNetworkAvailable(this@MainActivity)
                                            viewModel.navigateTo(screen)
                                            if (isOfflineLeaderboard) {
                                                viewModel.showErrorMessage("اتصال اینترنت برقرار نیست. لطفاً شبکه خود را بررسی کنید.")
                                            }
                                        }
                                    )
                                }
                            }

                            // Experience Feedback Dialog
                            if (uiState.showFeedbackDialog) {
                                ExperienceFeedbackDialog(
                                    isSubmitting = uiState.isSubmittingFeedback,
                                    onDismiss = { viewModel.markFeedbackShown() },
                                    onSubmitInternal = { rating, comment ->
                                        viewModel.submitInternalFeedback(rating, comment)
                                    },
                                    onOpenMyket = {
                                        val appPackage = this@MainActivity.packageName
                                        try {
                                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("myket://comment?id=$appPackage"))
                                            intent.setPackage("ir.mservices.market")
                                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            startActivity(intent)
                                        } catch (e: Exception) {
                                            try {
                                                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://myket.ir/app/$appPackage"))
                                                webIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                startActivity(webIntent)
                                            } catch (e2: Exception) {
                                                viewModel.showErrorMessage("امکان باز کردن مایکت یا مرورگر وجود ندارد.")
                                            }
                                        }
                                        viewModel.markFeedbackShown()
                                    }
                                )
                            }

                            // Global Floating 4D Alert host for screens without their own banner
                            if (uiState.currentScreen == AppScreen.LEADERBOARD ||
                                uiState.currentScreen == AppScreen.PROFILE
                            ) {
                                if (!uiState.errorMessage.isNullOrBlank()) {
                                    LuxuryFeedbackBanner(
                                        message = uiState.errorMessage,
                                        tone = FeedbackTone.ERROR,
                                        onDismiss = { viewModel.clearMessages() }
                                    )
                                } else if (!uiState.infoMessage.isNullOrBlank()) {
                                    LuxuryFeedbackBanner(
                                        message = uiState.infoMessage,
                                        tone = FeedbackTone.INFO,
                                        onDismiss = { viewModel.clearMessages() }
                                    )
                                }
                            }

                            // Celebratory Reward Modal
                            uiState.awardedPointsModal?.let { points ->
                                RewardCelebrationModal(
                                    pointsAwarded = points,
                                    onDismiss = { viewModel.dismissRewardModal() }
                                )
                            }

                            // Official Digital Payment Receipt Modal (Real Myket payments, PNG image only)
                            uiState.activeReceipt?.takeIf { !it.isTest }?.let { receipt ->
                                ReceiptDetailModal(
                                    receipt = receipt,
                                    isExporting = uiState.isExportingReceipt,
                                    actionMessage = uiState.receiptActionMessage,
                                    actionIsError = uiState.receiptActionIsError,
                                    onDismissActionMessage = { viewModel.clearReceiptActionMessage() },
                                    onSaveImage = { target ->
                                        viewModel.saveReceiptToGallery(target)
                                    },
                                    onShareImage = { target ->
                                        viewModel.shareReceipt(target) { chooserIntent ->
                                            try {
                                                startActivity(chooserIntent)
                                            } catch (_: android.content.ActivityNotFoundException) {
                                                viewModel.showErrorMessage("برنامه‌ای برای اشتراک‌گذاری این تصویر یافت نشد.")
                                            }
                                        }
                                    },
                                    onDismiss = { viewModel.dismissReceipt() }
                                )
                            }

                            // In-App Secure Browser Modal for Promo Banners
                            inAppBrowserUrl?.let { targetUrl ->
                                InAppBannerBrowserDialog(
                                    url = targetUrl,
                                    onOpenExternal = { extUrl ->
                                        openExternalSafeUrl(extUrl)
                                        inAppBrowserUrl = null
                                    },
                                    onDismiss = { inAppBrowserUrl = null }
                                )
                            }

                            // Brief Luxury Launch Fade Overlay
                            AnimatedVisibility(
                                visible = showLaunchOverlay,
                                enter = fadeIn(tween(150)),
                                exit = fadeOut(tween(350))
                            ) {
                                LuxuryLaunchOverlay()
                            }
                        }
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onStart() {
        super.onStart()
        try {
            val viewModel: MainViewModel = androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java]
            viewModel.refreshAdBanners(force = false)
        } catch (_: Exception) {
        }
    }
}

@Composable
private fun LuxuryLaunchOverlay() {
    val versionLabel = remember { "نسخه ${BuildConfig.VERSION_NAME.toPersianDigits()}" }

    LuxuryScreenCanvas {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .shadow(16.dp, RoundedCornerShape(24.dp), spotColor = GoldAccent.copy(alpha = 0.4f))
                        .clip(RoundedCornerShape(24.dp))
                        .border(1.5.dp, LuxuryBorderStrong, RoundedCornerShape(24.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_app_trophy),
                        contentDescription = "رقابت کن، جایزه ببر",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = "رقابت کن، جایزه ببر",
                    style = MaterialTheme.typography.headlineMedium,
                    color = WarmWhite
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "باشگاه رقابت و جوایز ایرانسل",
                    style = MaterialTheme.typography.bodySmall,
                    color = GoldLight
                )
            }

            Surface(
                shape = CircleShape,
                color = DarkGraySurface.copy(alpha = 0.68f),
                border = BorderStroke(1.dp, LuxuryBorderStrong.copy(alpha = 0.6f)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 28.dp)
            ) {
                Text(
                    text = versionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = GoldLight,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
        }
    }
}

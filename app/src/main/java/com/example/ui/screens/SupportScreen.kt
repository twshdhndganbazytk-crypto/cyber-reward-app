package com.example.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.FeedbackTone
import com.example.ui.components.LuxuryCard
import com.example.ui.components.LuxuryFeedbackBanner
import com.example.ui.components.LuxuryHairlineDivider
import com.example.ui.components.LuxuryHighlightCard
import com.example.ui.components.LuxuryPrimaryButton
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.LuxurySecondaryButton
import com.example.ui.components.LuxuryTopBar
import com.example.ui.theme.*

@Composable
fun SupportScreen(
    onBackToHome: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val supportEmail = stringResource(R.string.support_email)
    val screenTitle = stringResource(R.string.support_email_title)
    val sendLabel = stringResource(R.string.support_send_email)
    val copyLabel = stringResource(R.string.support_copy_email)

    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var feedbackTone by remember { mutableStateOf(FeedbackTone.SUCCESS) }

    BackHandler {
        onBackToHome()
    }

    val openEmailClient = {
        val mailUri = Uri.parse(
            "mailto:$supportEmail?subject=${Uri.encode("درخواست پشتیبانی - باشگاه رقابت")}"
        )
        val emailIntent = Intent(Intent.ACTION_SENDTO, mailUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            val chooser = Intent.createChooser(emailIntent, sendLabel).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            feedbackTone = FeedbackTone.ERROR
            feedbackMessage = "برنامه ایمیل روی دستگاه یافت نشد. می‌توانید آدرس $supportEmail را کپی کنید."
            Toast.makeText(context, "برنامه ایمیلی یافت نشد.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            feedbackTone = FeedbackTone.ERROR
            feedbackMessage = "امکان باز کردن برنامه ایمیل نبود. از دکمه کپی آدرس استفاده کنید."
        }
    }

    val copyEmailAddress = {
        clipboardManager.setText(AnnotatedString(supportEmail))
        feedbackTone = FeedbackTone.SUCCESS
        feedbackMessage = "آدرس ایمیل پشتیبانی کپی شد: $supportEmail"
        Toast.makeText(context, "آدرس ایمیل کپی شد.", Toast.LENGTH_SHORT).show()
    }

    LuxuryScreenCanvas {
        Column(modifier = Modifier.fillMaxSize()) {
            LuxuryTopBar(
                title = screenTitle,
                subtitle = "ارتباط مستقیم از طریق ایمیل",
                onBack = onBackToHome,
                backTestTag = "btn_support_back"
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                LuxuryFeedbackBanner(
                    message = feedbackMessage,
                    tone = feedbackTone,
                    onDismiss = { feedbackMessage = null }
                )

                LuxuryHighlightCard(contentPadding = PaddingValues(22.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(GoldGradientBrush)
                                .border(1.5.dp, GoldLight.copy(alpha = 0.75f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Email,
                                contentDescription = screenTitle,
                                tint = ObsidianBlack,
                                modifier = Modifier.size(34.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = "پشتیبانی فقط از طریق ایمیل",
                            style = MaterialTheme.typography.titleLarge,
                            color = WarmWhite,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "برای طرح پرسش‌ها، پیگیری امتیازها یا جوایز و ارسال پیشنهاد، پیام خود را مستقیماً به نشانی ایمیل رسمی پشتیبانی بفرستید.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { copyEmailAddress() }
                                .testTag("card_support_email_address"),
                            color = ObsidianBlack.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(14.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, LuxuryBorderStrong)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Email,
                                    contentDescription = null,
                                    tint = GoldLight,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = supportEmail,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = GoldLight,
                                    modifier = Modifier.testTag("support_email_text")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        LuxuryPrimaryButton(
                            text = sendLabel,
                            icon = Icons.AutoMirrored.Rounded.Send,
                            onClick = openEmailClient,
                            modifier = Modifier.testTag("btn_support_send_email")
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        LuxurySecondaryButton(
                            text = copyLabel,
                            icon = Icons.Rounded.ContentCopy,
                            onClick = copyEmailAddress,
                            modifier = Modifier.testTag("btn_support_copy_email")
                        )
                    }
                }

                LuxuryCard(
                    borderColor = CharcoalBorder,
                    contentPadding = PaddingValues(18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = GoldLight,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "نکات ارسال ایمیل برای پاسخگویی سریع‌تر",
                            style = MaterialTheme.typography.titleSmall,
                            color = WarmWhite
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    LuxuryHairlineDivider()
                    Spacer(modifier = Modifier.height(12.dp))

                    SupportEmailTipRow(text = "شماره تلفن همراه ثبت‌شده در حساب کاربری خود را در متن ایمیل بنویسید.")
                    Spacer(modifier = Modifier.height(8.dp))
                    SupportEmailTipRow(text = "در صورت پیگیری جایزه یا امتیاز، عنوان دقیق موضوع را در ایمیل ذکر کنید.")
                }

                Spacer(modifier = Modifier.height(104.dp))
            }
        }
    }
}

@Composable
private fun SupportEmailTipRow(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = SuccessGreen,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
    }
}

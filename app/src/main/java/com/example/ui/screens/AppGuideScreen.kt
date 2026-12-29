package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Leaderboard
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.LuxuryCard
import com.example.ui.components.LuxuryHairlineDivider
import com.example.ui.components.LuxuryScreenCanvas
import com.example.ui.components.LuxuryTopBar
import com.example.ui.theme.CharcoalBorder
import com.example.ui.theme.DarkGraySurface
import com.example.ui.theme.GoldAccent
import com.example.ui.theme.GoldLight
import com.example.ui.theme.LuxuryBorderStrong
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarmWhite

private data class GuideSection(
    val testTag: String,
    val title: String,
    val icon: ImageVector,
    val points: List<String>
)

private val appGuideSections = listOf(
    GuideSection(
        testTag = "guide_section_intro",
        title = "معرفی و هدف مسابقه",
        icon = Icons.Rounded.EmojiEvents,
        points = listOf(
            "«رقابت کن، جایزه ببر» یک مسابقه امتیازی روزانه ویژه مشترکین ایرانسل است.",
            "با تکمیل مربع‌های تبلیغاتی، امتیاز خود را افزایش داده و برای کسب رتبه‌های برتر دوره رقابت کنید."
        )
    ),
    GuideSection(
        testTag = "guide_section_squares",
        title = "سیستم ۱۰۰ مربع و ثبت امتیاز",
        icon = Icons.Rounded.GridView,
        points = listOf(
            "در هر روز ۱۰۰ مربع تبلیغاتی در اختیار شما قرار می‌گیرد و پس از ساعت ۲۴ به وقت تهران چرخه جدید آغاز می‌شود.",
            "پس از مشاهده کامل هر مربع، امتیاز آن به‌صورت موقت ذخیره می‌شود تا بتوانید یکجا ثبتش کنید.",
            "برای ثبت نهایی امتیازها دکمه «ارسال» را لمس کنید؛ در اولین ارسال حداقل ۵ مربع لازم است و پس از آن هر تعداد مربع قابل ارسال است.",
            "در صورت نزدن دکمه ارسال، مربع‌های دیده‌شده به‌صورت خودکار پیش از ساعت ۲۴ شب ارسال می‌شوند."
        )
    ),
    GuideSection(
        testTag = "guide_section_store",
        title = "فروشگاه و ضرایب امتیاز",
        icon = Icons.Rounded.Storefront,
        points = listOf(
            "پنل نقره‌ای (۷۰,۰۰۰ تومان): ضریب امتیاز شما به ۳ برابر افزایش می‌یابد (هر مربع = ۳ امتیاز).",
            "پنل طلایی (۱۲۰,۰۰۰ تومان): ضریب امتیاز شما به ۶ برابر افزایش می‌یابد (هر مربع = ۶ امتیاز).",
            "پکیج بازگشایی ۱۰۰ مربع و افزایش امتیاز (۸۰,۰۰۰ تومان): امتیاز طبق سطح فعلی شما محاسبه می‌شود (عادی: ۱۰۰، نقره‌ای: ۳۰۰، طلایی: ۶۰۰ امتیاز).",
            "پکیج بازگشایی ۵۰ مربع (۴۵,۰۰۰ تومان): امتیاز طبق سطح فعلی شما محاسبه می‌شود (عادی: ۵۰، نقره‌ای: ۱۵۰، طلایی: ۳۰۰ امتیاز).",
            "تمام خریدها صرفاً از طریق درگاه رسمی و امن مایکت انجام شده و پس از تایید دیجیتال ثبت می‌شوند."
        )
    ),
    GuideSection(
        testTag = "guide_section_ranking",
        title = "رده‌بندی، دوره‌ها و جوایز",
        icon = Icons.Rounded.Leaderboard,
        points = listOf(
            "امتیازهای تاییدشده به‌صورت خودکار در جدول رده‌بندی دوره جاری نمایش داده می‌شوند.",
            "با پایان هر دوره، نتایج بایگانی شده و دوره جدید با جوایز تازه آغاز می‌شود.",
            "اطلاعات هدیه دوره جاری در بخش «جوایز» درج می‌گردد و برندگان بر اساس رتبه نهایی انتخاب می‌شوند."
        )
    ),
    GuideSection(
        testTag = "guide_section_rules",
        title = "قوانین و امنیت حساب کاربری",
        icon = Icons.Rounded.VerifiedUser,
        points = listOf(
            "ورود با نام، نام خانوادگی و شماره تلفن معتبر و اختصاصی الزامی است.",
            "هرگونه استفاده از ابزارهای خودکار، ربات یا تقلب موجب حذف امتیاز و مسدودسازی حساب خواهد شد.",
            "امتیازها و سطح عضویت شما روی سرور محفوظ است و در صورت خروج، با ورود مجدد بازیابی می‌شود."
        )
    ),
    GuideSection(
        testTag = "guide_section_support",
        title = "پشتیبانی و ارتباط رسمی",
        icon = Icons.Rounded.SupportAgent,
        points = listOf(
            "برای پیگیری خریدها، گزارش خطا یا سوالات مربوط به جوایز، به بخش «پشتیبانی» مراجعه نمایید.",
            "با لمس دکمه «ارسال ایمیل به پشتیبانی»، پیام آماده در برنامه ایمیل شما باز می‌شود و تنها کافی است روی ارسال بزنید."
        )
    )
)

@Composable
fun AppGuideScreen(
    onBack: () -> Unit
) {
    BackHandler {
        onBack()
    }

    LuxuryScreenCanvas {
        Column(modifier = Modifier.fillMaxSize()) {
            LuxuryTopBar(
                title = "راهنما و قوانین",
                subtitle = "توضیحات کامل و مقررات برنامه",
                onBack = onBack,
                backTestTag = "btn_guide_back"
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Clean serious header summary
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = DarkGraySurface.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, LuxuryBorderStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                        .testTag("guide_intro_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(GoldAccent.copy(alpha = 0.14f))
                                .border(1.dp, GoldAccent.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MenuBook,
                                contentDescription = null,
                                tint = GoldLight,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "راهنمای جامع باشگاه رقابت",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                ),
                                color = GoldLight
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "مطالعه این بخش به شما کمک می‌کند تمام قوانین، نحوه امتیازگیری و شرایط فروشگاه را به‌صورت دقیق بدانید.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                lineHeight = 20.sp
                            )
                        }
                    }
                }

                // Clean categorized sections
                appGuideSections.forEach { section ->
                    GuideSectionCard(section = section)
                }

                // Subtle formal footer
                Text(
                    text = "رعایت مقررات فوق برای تمامی شرکت‌کنندگان الزامی است.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                )

                Spacer(modifier = Modifier.height(104.dp))
            }
        }
    }
}

@Composable
private fun GuideSectionCard(
    section: GuideSection
) {
    LuxuryCard(
        borderColor = CharcoalBorder,
        contentPadding = PaddingValues(16.dp),
        modifier = Modifier
            .widthIn(max = 600.dp)
            .testTag(section.testTag)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(GoldAccent)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Icon(
                imageVector = section.icon,
                contentDescription = null,
                tint = GoldLight,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = section.title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                ),
                color = WarmWhite
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        LuxuryHairlineDivider(useGoldAccent = false)
        Spacer(modifier = Modifier.height(10.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            section.points.forEach { point ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = GoldLight,
                        modifier = Modifier.padding(end = 8.dp, top = 1.dp)
                    )
                    Text(
                        text = point,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = WarmWhite.copy(alpha = 0.90f),
                        lineHeight = 21.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

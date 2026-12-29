package com.example

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Displays a high-priority heads-up system notification right after a user
 * successfully registers or logs in with their name and phone number.
 */
object WelcomeNotificationHelper {

    const val WELCOME_CHANNEL_ID = "reqabat_welcome_channel"
    const val WELCOME_NOTIFICATION_ID = 2002

    fun buildWelcomeContent(
        firstName: String,
        lastName: String = "",
        phoneNumber: String = ""
    ): Pair<String, String> {
        val fullName = listOf(firstName.trim(), lastName.trim())
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { "کاربر" }
        val title = "خوش آمدید، $fullName عزیز!"
        val cleanPhone = phoneNumber.trim()
        val body = if (cleanPhone.isNotBlank()) {
            "اطلاعات شما با شماره $cleanPhone با موفقیت ثبت شد. خوش آمدید کاربر! باتوجه، خواهشاً با اینترنت ایرانسل وارد برنامه شوید."
        } else {
            "اطلاعات شما با موفقیت ثبت شد. خوش آمدید کاربر! باتوجه، خواهشاً با اینترنت ایرانسل وارد برنامه شوید."
        }
        return title to body
    }

    @SuppressLint("MissingPermission")
    fun showWelcomeNotification(
        context: Context,
        firstName: String,
        lastName: String = "",
        phoneNumber: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val appContext = context.applicationContext
        if (!CompetitionReminderManager.hasNotificationPermission(appContext)) {
            return false
        }
        val notificationManager =
            appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    WELCOME_CHANNEL_ID,
                    "خوش‌آمدگویی و ثبت‌نام",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "اعلان تایید ثبت‌نام موفق و خوش‌آمدگویی به کاربران"
                    enableVibration(true)
                }
                notificationManager.createNotificationChannel(channel)
            }

            val (title, body) = buildWelcomeContent(firstName, lastName, phoneNumber)
            val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val contentPendingIntent = PendingIntent.getActivity(
                appContext,
                WELCOME_NOTIFICATION_ID,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val largeIconBitmap = runCatching {
                BitmapFactory.decodeResource(appContext.resources, R.drawable.ic_app_trophy)
            }.getOrNull()

            val builder = NotificationCompat.Builder(appContext, WELCOME_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_trophy)
                .setColor(0xFFD4AF37.toInt())
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setContentIntent(contentPendingIntent)
                .setAutoCancel(true)
                .setWhen(nowMs)
                .setShowWhen(true)

            if (largeIconBitmap != null) {
                builder.setLargeIcon(largeIconBitmap)
            }

            notificationManager.notify(WELCOME_NOTIFICATION_ID, builder.build())
            true
        }.getOrDefault(false)
    }
}

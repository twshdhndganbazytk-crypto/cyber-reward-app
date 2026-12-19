package com.example

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.remote.BackendRepository
import com.example.data.remote.Result as RepoResult
import com.example.ui.components.toPersianDigits
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

object SquaresSyncScheduler {
    private const val TAG = "SquaresSyncScheduler"
    const val UNIQUE_MIDNIGHT_SYNC_WORK = "pending_squares_midnight_sync"
    const val SYNC_CHANNEL_ID = "SQUARES_AUTO_SYNC_CHANNEL"
    const val SYNC_NOTIFICATION_ID = 1042

    /**
     * Computes delay in milliseconds until the next 12:00 AM (00:00) Tehran time.
     * Uses a small jitter buffer (60s) if already within seconds of midnight so WorkManager
     * fires reliably right after the day rolls over or right before midnight.
     */
    fun calculateDelayToNextIranMidnightMs(nowMs: Long = System.currentTimeMillis()): Long {
        val tehran = TimeZone.getTimeZone("Asia/Tehran")
        val cal = Calendar.getInstance(tehran).apply {
            timeInMillis = nowMs
            // Schedule at 23:55 Tehran time so pending squares are submitted BEFORE midnight cycle reset
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 55)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMs + 60_000L) {
            // If it's already between 23:54 and 23:59:59, run shortly (in 60s) before cycle expires
            val endOfDayCal = Calendar.getInstance(tehran).apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val msUntilMidnight = endOfDayCal.timeInMillis - nowMs
            return if (msUntilMidnight > 30_000L) {
                (msUntilMidnight - 20_000L).coerceAtLeast(10_000L)
            } else {
                10_000L
            }
        }
        return (cal.timeInMillis - nowMs).coerceAtLeast(60_000L)
    }

    fun scheduleMidnightSync(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val prefs = PreferencesManager(appContext)
        if (!prefs.isLoggedIn || prefs.userId.isBlank()) return
        try {
            val delayMs = calculateDelayToNextIranMidnightMs(nowMs)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val workRequest = OneTimeWorkRequestBuilder<PendingSquaresSyncWorker>()
                .setConstraints(constraints)
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(UNIQUE_MIDNIGHT_SYNC_WORK)
                .build()
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                UNIQUE_MIDNIGHT_SYNC_WORK,
                ExistingWorkPolicy.KEEP,
                workRequest
            )
            Log.d(TAG, "Scheduled midnight auto-sync in ${delayMs / 1000}s")
        } catch (e: Exception) {
            Log.w(TAG, "Unable to schedule midnight sync work", e)
        }
    }

    fun cancelMidnightSync(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_MIDNIGHT_SYNC_WORK)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyAutoSyncSuccess(context: Context, acceptedCount: Int, awardedPoints: Int) {
        val prefs = PreferencesManager(context)
        if (!prefs.notificationsEnabled) return
        if (!CompetitionReminderManager.hasNotificationPermission(context)) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                SYNC_CHANNEL_ID,
                "ثبت خودکار امتیاز مربع‌ها",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "اطلاع‌رسانی ارسال خودکار امتیاز مربع‌های دیده‌شده تا ساعت ۱۲ شب"
            }
            nm.createNotificationChannel(channel)
        }
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            1042,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = "${acceptedCount.toPersianDigits()} مربع دیده‌شده به‌صورت خودکار ثبت شد و ${awardedPoints.toPersianDigits()} امتیاز به حساب شما افزوده گردید."
        val notification = NotificationCompat.Builder(context, SYNC_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_trophy)
            .setColor(0xFFD4AF37.toInt())
            .setContentTitle("ثبت خودکار امتیازهای امروز")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        nm.notify(SYNC_NOTIFICATION_ID, notification)
    }
}

class PendingSquaresSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val prefs = PreferencesManager(appContext)
        if (!prefs.isLoggedIn || prefs.userId.isBlank()) {
            return Result.success()
        }
        val db = AppDatabase.getInstance(appContext)
        val repo = BackendRepository(appContext, db, prefs)
        val pendingCount = repo.getPendingSyncCount(prefs.userId)
        if (pendingCount == 0) {
            return Result.success()
        }

        return when (val res = repo.submitPendingSquaresBatch(prefs.userId, forceIgnoreMinCount = true)) {
            is RepoResult.Success -> {
                if (res.data.acceptedCount > 0) {
                    SquaresSyncScheduler.notifyAutoSyncSuccess(
                        context = appContext,
                        acceptedCount = res.data.acceptedCount,
                        awardedPoints = res.data.awardedPoints
                    )
                }
                Result.success()
            }
            is RepoResult.Error -> {
                if (res.code in 400..499) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        }
    }
}

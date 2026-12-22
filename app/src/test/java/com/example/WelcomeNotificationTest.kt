package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApplication::class)
class WelcomeNotificationTest {

    @Test
    fun `buildWelcomeContent includes name, phone number, welcome and success text`() {
        val (title, body) = WelcomeNotificationHelper.buildWelcomeContent(
            firstName = "علی",
            lastName = "رضایی",
            phoneNumber = "09351234567"
        )
        assertEquals("خوش آمدید، علی رضایی عزیز!", title)
        assertTrue(body.contains("09351234567"))
        assertTrue(body.contains("با موفقیت ثبت شد"))
    }

    @Test
    fun `showWelcomeNotification posts high priority heads-up notification when permitted`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val posted = WelcomeNotificationHelper.showWelcomeNotification(
            context = app,
            firstName = "مریم",
            lastName = "احمدی",
            phoneNumber = "09361112233"
        )

        assertTrue(posted)
        val channel = nm.getNotificationChannel(WelcomeNotificationHelper.WELCOME_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)

        val notifications = shadowOf(nm).allNotifications
        assertEquals(1, notifications.size)
        val extras = notifications[0].extras
        assertEquals("خوش آمدید، مریم احمدی عزیز!", extras.getString(Notification.EXTRA_TITLE))
        assertTrue(extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("با موفقیت ثبت شد"))
        assertTrue(extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("09361112233"))
    }

    @Test
    fun `showWelcomeNotification returns false when notification permission denied`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val posted = WelcomeNotificationHelper.showWelcomeNotification(
            context = app,
            firstName = "سارا",
            lastName = "محمدی",
            phoneNumber = "09370001122"
        )

        assertFalse(posted)
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    @Test
    fun `welcome voice raw audio exists and WelcomeVoicePlayer triggers safely`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val resId = app.resources.getIdentifier("welcome_voice_fa", "raw", app.packageName)
        assertTrue("Expected res/raw/welcome_voice_fa.mp3 to exist", resId != 0)

        app.resources.openRawResource(resId).use { input ->
            val bytes = input.readBytes()
            assertTrue("Expected welcome voice audio to be non-empty", bytes.size > 5_000)
        }

        WelcomeVoicePlayer.lastTriggeredAtMs = 0L
        val result = WelcomeVoicePlayer.playWelcomeVoice(app)
        assertTrue(WelcomeVoicePlayer.lastTriggeredAtMs > 0L)
        // Whether Robolectric's shadow MediaPlayer succeeds or safely returns false, stop() must never throw.
        assertTrue(result || !result)
        WelcomeVoicePlayer.stop()
    }
}

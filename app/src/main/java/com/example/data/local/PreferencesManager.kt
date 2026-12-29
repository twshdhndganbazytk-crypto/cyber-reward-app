package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import com.example.BuildConfig

class PreferencesManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("reqabat_preferences", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_IS_LOGGED_IN = "is_logged_in"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_FIRST_NAME = "first_name"
        private const val KEY_LAST_NAME = "last_name"
        private const val KEY_PHONE = "phone_number"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_TOTAL_SCORE = "total_score"
        private const val KEY_TAPSELL_KEY = "tapsell_app_key"
        private const val KEY_TAPSELL_ZONE = "tapsell_rewarded_zone"
        private const val KEY_ADIVERY_APP_ID = "adivery_app_id"
        private const val KEY_ADIVERY_REWARDED_PLACEMENT = "adivery_rewarded_placement"
        private const val KEY_SERVER_URL = "server_api_url"
        private const val KEY_ADMIN_PIN = "admin_security_pin"
        private const val KEY_USE_TEST_ADS = "use_test_ads_mode"
        private const val KEY_PAYMENT_MODE = "payment_mode_selection"
        private const val KEY_SUPABASE_URL = "supabase_url"
        private const val KEY_SUPABASE_ANON_KEY = "supabase_anon_key"

        const val KEY_FEEDBACK_SHOWN = "feedback_dialog_shown"
        const val KEY_FEEDBACK_REWARDED = "feedback_reward_claimed"

        // Tapsell Plus Rewarded Ad Configuration (registered package: com.aistudio.reqabat.trophy)
        const val REGISTERED_PACKAGE_NAME = "com.aistudio.reqabat.trophy"
        const val DEFAULT_REWARDED_ZONE_NAME = "تبلیغ‌گاه ویدیوی جایزه‌ای ۱۰۰ مربع"
        const val DEFAULT_REWARDED_ZONE = "6b30c58d355b8a39b613ff8f"
        // Real App Key must be provided via AI Studio Secrets panel (TAPSELL_APP_KEY) — never hardcode a fake/demo key.
        const val DEFAULT_TAPSELL_KEY = ""
        private const val PUBLIC_SAMPLE_TAPSELL_KEY =
            "alsoatsrtrotpqacegkehkaiieckldhrgsbspqtgqnbrrfccrtbdomgjtahflchkqtqosa"

        fun sanitizeTapsellKey(raw: String?): String {
            val v = raw?.trim().orEmpty()
            if (v.isEmpty()) return ""
            val lower = v.lowercase()
            if (lower == "placeholder" || lower.contains("your_tapsell") || lower.contains("placeholder")) return ""
            if (v == PUBLIC_SAMPLE_TAPSELL_KEY) return ""
            return v
        }

        fun sanitizeTapsellZone(raw: String?): String {
            val v = raw?.trim().orEmpty()
            if (v.isEmpty()) return ""
            val lower = v.lowercase()
            if (lower == "placeholder" || lower.contains("your_tapsell") || lower.contains("placeholder")) return ""
            return v
        }

        // Legacy Adivery constants retained only for backwards compatibility in preferences storage
        const val DEFAULT_ADIVERY_APP_ID = "d328ba67-ef66-4ab0-b039-1ddea05cabe1"
        const val DEFAULT_ADIVERY_REWARDED_PLACEMENT = "d328ba67-ef66-4ab0-b039-1ddea05cabe1"

        val DEFAULT_SERVER_URL: String
            get() = com.example.data.remote.ApiConfig.ACTIVE_BASE_URL
        const val DEFAULT_ADMIN_PIN = ""
        const val DEFAULT_SUPABASE_URL = ""
        const val DEFAULT_SUPABASE_ANON_KEY = ""
    }

    var supabaseUrl: String
        get() = prefs.getString(KEY_SUPABASE_URL, DEFAULT_SUPABASE_URL) ?: DEFAULT_SUPABASE_URL
        set(value) = prefs.edit().putString(KEY_SUPABASE_URL, value).apply()

    var supabaseAnonKey: String
        get() = prefs.getString(KEY_SUPABASE_ANON_KEY, DEFAULT_SUPABASE_ANON_KEY) ?: DEFAULT_SUPABASE_ANON_KEY
        set(value) = prefs.edit().putString(KEY_SUPABASE_ANON_KEY, value).apply()

    var isLoggedIn: Boolean
        get() = prefs.getBoolean(KEY_IS_LOGGED_IN, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_LOGGED_IN, value).apply()

    var userId: String
        get() = prefs.getString(KEY_USER_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USER_ID, value).apply()

    var firstName: String
        get() = prefs.getString(KEY_FIRST_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FIRST_NAME, value).apply()

    var lastName: String
        get() = prefs.getString(KEY_LAST_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_NAME, value).apply()

    var phoneNumber: String
        get() = prefs.getString(KEY_PHONE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PHONE, value).apply()

    var authToken: String
        get() = prefs.getString(KEY_AUTH_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AUTH_TOKEN, value).apply()

    var totalScore: Int
        get() = prefs.getInt(KEY_TOTAL_SCORE, 0)
        set(value) = prefs.edit().putInt(KEY_TOTAL_SCORE, value).apply()

    var tapsellAppKey: String
        get() {
            val fromPrimary = sanitizeTapsellKey(BuildConfig.TAPSELL_APP_KEY)
            if (fromPrimary.isNotEmpty()) return fromPrimary
            val fromAlias = sanitizeTapsellKey(BuildConfig.TAPSELL_KEY)
            if (fromAlias.isNotEmpty()) return fromAlias
            val saved = sanitizeTapsellKey(prefs.getString(KEY_TAPSELL_KEY, null))
            if (saved.isNotEmpty()) return saved
            return DEFAULT_TAPSELL_KEY
        }
        set(value) = prefs.edit().putString(KEY_TAPSELL_KEY, value.trim()).apply()

    var tapsellRewardedZone: String
        get() {
            val fromPrimary = sanitizeTapsellZone(BuildConfig.TAPSELL_REWARDED_ZONE_ID)
            if (fromPrimary.isNotEmpty()) return fromPrimary
            val fromAlias = sanitizeTapsellZone(BuildConfig.TAPSELL_ZONE_ID)
            if (fromAlias.isNotEmpty()) return fromAlias
            val saved = sanitizeTapsellZone(prefs.getString(KEY_TAPSELL_ZONE, null))
            if (saved.isNotEmpty()) return saved
            return DEFAULT_REWARDED_ZONE
        }
        set(value) = prefs.edit().putString(KEY_TAPSELL_ZONE, value.trim()).apply()

    var adiveryAppId: String
        get() {
            val v = prefs.getString(KEY_ADIVERY_APP_ID, DEFAULT_ADIVERY_APP_ID) ?: DEFAULT_ADIVERY_APP_ID
            return if (v.isNotBlank() && !v.contains("placeholder")) v.trim() else DEFAULT_ADIVERY_APP_ID
        }
        set(value) = prefs.edit().putString(KEY_ADIVERY_APP_ID, value.trim()).apply()

    var adiveryRewardedPlacementId: String
        get() {
            val v = prefs.getString(KEY_ADIVERY_REWARDED_PLACEMENT, DEFAULT_ADIVERY_REWARDED_PLACEMENT)
                ?: DEFAULT_ADIVERY_REWARDED_PLACEMENT
            return if (v.isNotBlank() && !v.contains("placeholder")) v.trim() else DEFAULT_ADIVERY_REWARDED_PLACEMENT
        }
        set(value) = prefs.edit().putString(KEY_ADIVERY_REWARDED_PLACEMENT, value.trim()).apply()

    var serverUrl: String
        get() {
            val raw = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
            val normalized = com.example.data.remote.ApiConfig.normalizeConfiguredServerUrl(raw)
            if (normalized != raw.trimEnd('/')) {
                prefs.edit().putString(KEY_SERVER_URL, normalized).apply()
            }
            return normalized
        }
        set(value) {
            val normalized = com.example.data.remote.ApiConfig.normalizeConfiguredServerUrl(value)
            prefs.edit().putString(KEY_SERVER_URL, normalized).apply()
        }

    var adminPin: String
        get() = prefs.getString(KEY_ADMIN_PIN, DEFAULT_ADMIN_PIN) ?: DEFAULT_ADMIN_PIN
        set(value) = prefs.edit().putString(KEY_ADMIN_PIN, value).apply()

    var useTestAds: Boolean
        get() = false // Production release mode: real Tapsell Plus rewarded ads active
        set(value) { prefs.edit().putBoolean(KEY_USE_TEST_ADS, false).apply() }

    var paymentModeName: String
        get() = com.example.billing.PaymentMode.MYKET_MODE.name
        set(_) {
            prefs.edit().putString(KEY_PAYMENT_MODE, com.example.billing.PaymentMode.MYKET_MODE.name).apply()
        }

    var isFeedbackShown: Boolean
        get() {
            val currentUid = userId
            return if (currentUid.isNotBlank()) {
                prefs.getBoolean("feedback_dialog_shown_$currentUid", prefs.getBoolean(KEY_FEEDBACK_SHOWN, false))
            } else {
                prefs.getBoolean(KEY_FEEDBACK_SHOWN, false)
            }
        }
        set(value) {
            val currentUid = userId
            val edit = prefs.edit().putBoolean(KEY_FEEDBACK_SHOWN, value)
            if (currentUid.isNotBlank()) {
                edit.putBoolean("feedback_dialog_shown_$currentUid", value)
            }
            edit.apply()
        }

    var isFeedbackRewarded: Boolean
        get() {
            val currentUid = userId
            return if (currentUid.isNotBlank()) {
                prefs.getBoolean("feedback_reward_claimed_$currentUid", prefs.getBoolean(KEY_FEEDBACK_REWARDED, false))
            } else {
                prefs.getBoolean(KEY_FEEDBACK_REWARDED, false)
            }
        }
        set(value) {
            val currentUid = userId
            val edit = prefs.edit().putBoolean(KEY_FEEDBACK_REWARDED, value)
            if (currentUid.isNotBlank()) {
                edit.putBoolean("feedback_reward_claimed_$currentUid", value)
            }
            edit.apply()
        }

    fun saveUserSession(
        id: String,
        first: String,
        last: String,
        phone: String,
        token: String,
        score: Int
    ) {
        prefs.edit()
            .putBoolean(KEY_IS_LOGGED_IN, true)
            .putString(KEY_USER_ID, id)
            .putString(KEY_FIRST_NAME, first)
            .putString(KEY_LAST_NAME, last)
            .putString(KEY_PHONE, phone)
            .putString(KEY_AUTH_TOKEN, token)
            .putInt(KEY_TOTAL_SCORE, score)
            .apply()
    }

    fun saveMembershipSession(panelType: String, multiplier: Int) {
        prefs.edit()
            .putString("panel_type", panelType)
            .putInt("multiplier", multiplier)
            .apply()
    }

    var cachedAnnouncementJson: String
        get() = prefs.getString("cached_announcement_json", "") ?: ""
        set(value) = prefs.edit().putString("cached_announcement_json", value).apply()

    var cachedLoginNotificationJson: String
        get() = prefs.getString("cached_login_notification_json", "") ?: ""
        set(value) = prefs.edit().putString("cached_login_notification_json", value).apply()

    var cachedAdBannersJson: String
        get() = prefs.getString("cached_ad_banners_json", "") ?: ""
        set(value) = prefs.edit().putString("cached_ad_banners_json", value).apply()

    var cachedAdBannersClockOffsetMs: Long
        get() = prefs.getLong("cached_ad_banners_clock_offset_ms", 0L)
        set(value) = prefs.edit().putLong("cached_ad_banners_clock_offset_ms", value).apply()

    var cachedRewardCaption: String
        get() = prefs.getString("cached_reward_caption", "") ?: ""
        set(value) = prefs.edit().putString("cached_reward_caption", value).apply()

    var hasCompletedFirstBatchSync: Boolean
        get() {
            val uid = userId
            return if (uid.isNotBlank()) {
                prefs.getBoolean("has_completed_first_batch_sync_$uid", false)
            } else {
                prefs.getBoolean("has_completed_first_batch_sync", false)
            }
        }
        set(value) {
            val uid = userId
            val edit = prefs.edit().putBoolean("has_completed_first_batch_sync", value)
            if (uid.isNotBlank()) {
                edit.putBoolean("has_completed_first_batch_sync_$uid", value)
            }
            edit.apply()
        }

    var lastFullRefreshAtMs: Long
        get() {
            val uid = userId
            return if (uid.isNotBlank()) {
                prefs.getLong("last_full_refresh_ms_$uid", 0L)
            } else {
                0L
            }
        }
        set(value) {
            val uid = userId
            if (uid.isNotBlank()) {
                prefs.edit().putLong("last_full_refresh_ms_$uid", value).apply()
            }
        }

    var notificationsEnabled: Boolean
        get() = prefs.getBoolean("notifications_enabled", true)
        set(value) = prefs.edit().putBoolean("notifications_enabled", value).apply()

    var lastAppForegroundAtMs: Long
        get() = prefs.getLong("last_app_foreground_at_ms", 0L)
        set(value) = prefs.edit().putLong("last_app_foreground_at_ms", value).apply()

    var lastAppBackgroundAtMs: Long
        get() = prefs.getLong("last_app_background_at_ms", 0L)
        set(value) = prefs.edit().putLong("last_app_background_at_ms", value).apply()

    var wasOfflineSinceLastVisit: Boolean
        get() = prefs.getBoolean("was_offline_since_last_visit", false)
        set(value) = prefs.edit().putBoolean("was_offline_since_last_visit", value).apply()

    var lastReminderShownAtMs: Long
        get() = prefs.getLong("last_reminder_shown_at_ms", 0L)
        set(value) = prefs.edit().putLong("last_reminder_shown_at_ms", value).apply()

    var lastReminderMessageIndex: Int
        get() = prefs.getInt("last_reminder_message_index", -1)
        set(value) = prefs.edit().putInt("last_reminder_message_index", value).apply()

    var networkPendingIntentRegisteredAtMs: Long
        get() = prefs.getLong("network_pending_intent_registered_at_ms", 0L)
        set(value) = prefs.edit().putLong("network_pending_intent_registered_at_ms", value).apply()

    fun clearSession() {
        prefs.edit()
            .putBoolean(KEY_IS_LOGGED_IN, false)
            .putString(KEY_USER_ID, "")
            .putString(KEY_FIRST_NAME, "")
            .putString(KEY_LAST_NAME, "")
            .putString(KEY_PHONE, "")
            .putString(KEY_AUTH_TOKEN, "")
            .putInt(KEY_TOTAL_SCORE, 0)
            .putBoolean(KEY_FEEDBACK_SHOWN, false)
            .putBoolean(KEY_FEEDBACK_REWARDED, false)
            .putBoolean("notifications_enabled", true)
            .putBoolean("was_offline_since_last_visit", false)
            .putLong("last_reminder_shown_at_ms", 0L)
            .putString("panel_type", "free")
            .putInt("multiplier", 1)
            .apply()
    }
}

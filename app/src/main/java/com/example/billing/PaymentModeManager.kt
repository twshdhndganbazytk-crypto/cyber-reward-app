package com.example.billing

import com.example.data.local.PreferencesManager

/**
 * Production payment mode locked strictly to the official Myket IAB gateway ([MYKET_MODE]).
 * Sandbox / simulated payments have been permanently disabled for release readiness.
 */
enum class PaymentMode(val labelFa: String) {
    MYKET_MODE("درگاه رسمی مایکت")
}

/**
 * Ensures all store purchases route exclusively through the official Myket billing SDK.
 */
class PaymentModeManager(
    private val prefs: PreferencesManager
) {
    val activeMode: PaymentMode
        get() = PaymentMode.MYKET_MODE

    fun ensureProductionMode() {
        prefs.paymentModeName = PaymentMode.MYKET_MODE.name
    }
}

package com.agustingigena.jumpvoice.data

import android.content.Context

enum class ErrorReportConsent { UNSET, GRANTED, DENIED }

class ErrorReportConsentStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val consent: ErrorReportConsent
        get() = when (prefs.getString(KEY_CONSENT, null)) {
            "granted" -> ErrorReportConsent.GRANTED
            "denied" -> ErrorReportConsent.DENIED
            else -> ErrorReportConsent.UNSET
        }

    fun set(value: ErrorReportConsent) {
        prefs.edit()
            .apply {
                if (value == ErrorReportConsent.UNSET) remove(KEY_CONSENT) else putString(KEY_CONSENT, value.name.lowercase())
                remove(KEY_PENDING)
            }
            .apply()
    }

    fun markPromptPending() {
        if (consent == ErrorReportConsent.UNSET) {
            prefs.edit().putBoolean(KEY_PENDING, true).apply()
        }
    }

    fun hasPendingPrompt(): Boolean =
        consent == ErrorReportConsent.UNSET && prefs.getBoolean(KEY_PENDING, false)

    companion object {
        const val PREFS_NAME = "jumpvoice_error_consent"
        private const val KEY_CONSENT = "consent"
        private const val KEY_PENDING = "pending_prompt"
    }
}

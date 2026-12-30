package com.mobileguardian.user.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Hardware-backed EncryptedSharedPreferences for storing auth session tokens,
 * server URL, and cached shutdown authorization timestamp safely.
 */
object SecurePrefs {
    private const val FILE = "mobile_guardian_secure"

    private fun prefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                FILE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        }
    }

    fun saveSession(context: Context, token: String, mobile: String, serverUrl: String) {
        prefs(context).edit()
            .putString("token", token)
            .putString("mobile", mobile)
            .putString("server_url", serverUrl.trim().trimEnd('/'))
            .apply()
    }

    fun clearSession(context: Context) {
        prefs(context).edit().remove("token").apply()
    }

    fun token(context: Context): String = prefs(context).getString("token", "") ?: ""
    fun mobile(context: Context): String = prefs(context).getString("mobile", "") ?: ""
    fun serverUrl(context: Context): String =
        prefs(context).getString("server_url", "http://10.0.2.2:4520") ?: "http://10.0.2.2:4520"

    fun setServerUrl(context: Context, url: String) {
        prefs(context).edit().putString("server_url", url.trim().trimEnd('/')).apply()
    }

    fun setProtectionEnabledCache(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("protection_enabled", enabled).apply()
    }

    fun isProtectionEnabledCache(context: Context): Boolean =
        prefs(context).getBoolean("protection_enabled", true)

    /** Temporary grace window after valid shutdown password entry so user can tap Power Off cleanly. */
    fun authorizeShutdownTemporarily(context: Context, durationMs: Long = 20_000L) {
        prefs(context).edit().putLong("shutdown_auth_until", System.currentTimeMillis() + durationMs).apply()
    }

    fun isShutdownTemporarilyAuthorized(context: Context): Boolean =
        System.currentTimeMillis() < prefs(context).getLong("shutdown_auth_until", 0L)
}

package com.mobileguardian.parent.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object ParentSecurePrefs {
    private const val FILE = "mobile_guardian_parent_secure"

    private fun prefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context, FILE, masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        }
    }

    fun saveSession(ctx: Context, token: String, serverUrl: String, mobile: String) {
        prefs(ctx).edit()
            .putString("token", token)
            .putString("server_url", serverUrl.trim().trimEnd('/'))
            .putString("mobile", mobile)
            .apply()
    }

    fun clear(ctx: Context) { prefs(ctx).edit().remove("token").apply() }
    fun token(ctx: Context): String = prefs(ctx).getString("token", "") ?: ""
    fun serverUrl(ctx: Context): String = prefs(ctx).getString("server_url", "http://10.0.2.2:4520") ?: "http://10.0.2.2:4520"
    fun mobile(ctx: Context): String = prefs(ctx).getString("mobile", "") ?: ""
}

package com.mobileguardian.user.security

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import com.mobileguardian.user.data.GuardianApi
import com.mobileguardian.user.data.SecurePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Monitors real Android lock-screen failed unlock attempts (onPasswordFailed)
 * and reports them to the registered parent monitoring backend.
 */
class GuardianDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        super.onPasswordFailed(context, intent, user)
        val token = SecurePrefs.token(context)
        if (token.isBlank() || !SecurePrefs.isProtectionEnabledCache(context)) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snap = LocationHelper.getSnapshot(context)
                val payload = JSONObject().apply {
                    put("eventType", "LOCK_SCREEN_WRONG_PASSWORD")
                    put("batteryPct", snap.batteryPct)
                    if (snap.latitude != null) put("latitude", snap.latitude)
                    if (snap.longitude != null) put("longitude", snap.longitude)
                    if (snap.accuracyMeters != null) put("accuracyMeters", snap.accuracyMeters)
                    put("note", "SECURITY ALERT! Incorrect lock-screen password entered on your registered device.")
                }
                GuardianApi.post(
                    SecurePrefs.serverUrl(context),
                    "/api/user/security-events/unauthorized-shutdown",
                    payload,
                    token
                )
            } finally {
                pending.finish()
            }
        }
    }
}

package com.mobileguardian.user.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mobileguardian.user.data.GuardianApi
import com.mobileguardian.user.data.SecurePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Best-effort ACTION_SHUTDOWN alert dispatched immediately when Android begins power-off.
 */
class ShutdownBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_SHUTDOWN &&
            intent.action != "android.intent.action.QUICKBOOT_POWEROFF"
        ) return
        val token = SecurePrefs.token(context)
        if (token.isBlank() || !SecurePrefs.isProtectionEnabledCache(context)) return
        if (SecurePrefs.isShutdownTemporarilyAuthorized(context)) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snap = LocationHelper.getSnapshot(context)
                val payload = JSONObject().apply {
                    put("eventType", "UNAUTHORIZED_SHUTDOWN_ATTEMPT")
                    put("batteryPct", snap.batteryPct)
                    if (snap.latitude != null) put("latitude", snap.latitude)
                    if (snap.longitude != null) put("longitude", snap.longitude)
                    put("note", "SECURITY ALERT! Device shutdown initiated without Mobile Guardian authorization.")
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

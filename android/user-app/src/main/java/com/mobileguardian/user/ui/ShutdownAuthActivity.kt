package com.mobileguardian.user.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.mobileguardian.user.data.GuardianApi
import com.mobileguardian.user.data.SecurePrefs
import com.mobileguardian.user.security.DualCameraCapturer
import com.mobileguardian.user.security.LocationHelper
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Full-screen Shutdown Password Authentication Gate.
 * - Correct password: authorizes shutdown (sets 20s grace window so user can tap Power Off).
 * - Incorrect password: captures FRONT + REAR images via CameraX, fetches GPS + timestamp,
 *   and sends an immediate SECURITY ALERT to the registered parent monitoring app.
 */
class ShutdownAuthActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MobileGuardianTheme {
                ShutdownGateScreen(
                    onAuthorized = {
                        SecurePrefs.authorizeShutdownTemporarily(this, 20_000L)
                        finish()
                    },
                    onUnauthorized = { onFinished ->
                        triggerUnauthorizedWorkflow(onFinished)
                    },
                    onVerify = { pw, onResult ->
                        lifecycleScope.launch {
                            val res = GuardianApi.post(
                                SecurePrefs.serverUrl(this@ShutdownAuthActivity),
                                "/api/user/verify-shutdown-password",
                                JSONObject().put("password", pw),
                                SecurePrefs.token(this@ShutdownAuthActivity)
                            )
                            onResult(res.ok && res.body.optBoolean("authorized", false))
                        }
                    },
                    onCancel = { finish() }
                )
            }
        }
    }

    private fun triggerUnauthorizedWorkflow(onFinished: (String) -> Unit) {
        DualCameraCapturer.captureFrontAndRear(this, this) { front, rear ->
            lifecycleScope.launch {
                val snap = LocationHelper.getSnapshot(this@ShutdownAuthActivity)
                val payload = JSONObject().apply {
                    put("eventType", "UNAUTHORIZED_SHUTDOWN_ATTEMPT")
                    put("batteryPct", snap.batteryPct)
                    if (snap.latitude != null) put("latitude", snap.latitude)
                    if (snap.longitude != null) put("longitude", snap.longitude)
                    if (snap.accuracyMeters != null) put("accuracyMeters", snap.accuracyMeters)
                    if (front != null) put("frontImageBase64", front)
                    if (rear != null) put("rearImageBase64", rear)
                    put(
                        "note",
                        "SECURITY ALERT! An unauthorized shutdown attempt has been detected on your registered device. Security event details and available location information are attached."
                    )
                }
                val res = GuardianApi.post(
                    SecurePrefs.serverUrl(this@ShutdownAuthActivity),
                    "/api/user/security-events/unauthorized-shutdown",
                    payload,
                    SecurePrefs.token(this@ShutdownAuthActivity)
                )
                onFinished(
                    if (res.ok) "SECURITY ALERT sent to parent with available camera & location data."
                    else "Alert logged locally (${res.body.optString("error", "network error")})."
                )
            }
        }
    }
}

@Composable
private fun ShutdownGateScreen(
    onAuthorized: () -> Unit,
    onUnauthorized: ((String) -> Unit) -> Unit,
    onVerify: (String, (Boolean) -> Unit) -> Unit,
    onCancel: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Enter your Mobile Guardian security password to authorize device shutdown.") }
    var isError by remember { mutableStateOf(false) }

    Surface(modifier = Modifier.fillMaxSize(), color = Navy950) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = null,
                tint = if (isError) AlertRed else AccentBlue,
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "Shutdown Protection Active",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = if (isError) AlertRed else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
            )
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Security Password") },
                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = {
                    if (password.isBlank()) return@Button
                    busy = true
                    onVerify(password) { ok ->
                        if (ok) {
                            onAuthorized()
                        } else {
                            isError = true
                            status = "Incorrect password! Capturing security photos & alerting parent..."
                            onUnauthorized { msg ->
                                status = msg
                                busy = false
                                password = ""
                            }
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text(if (busy) "Verifying..." else "Authorize Shutdown")
            }
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onCancel, enabled = !busy) {
                Text("Cancel Shutdown")
            }
        }
    }
}

package com.mobileguardian.user.ui

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mobileguardian.user.data.GuardianApi
import com.mobileguardian.user.data.SecurePrefs
import com.mobileguardian.user.security.GuardianDeviceAdminReceiver
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val permsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Dashboard refreshes status automatically */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MobileGuardianTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Navy950) {
                    UserAppRoot(
                        onRequestPermissions = {
                            val list = mutableListOf(
                                Manifest.permission.CAMERA,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                list.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permsLauncher.launch(list.toTypedArray())
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun UserAppRoot(onRequestPermissions: () -> Unit) {
    val ctx = LocalContext.current
    var token by remember { mutableStateOf(SecurePrefs.token(ctx)) }
    var screen by remember { mutableStateOf(if (token.isNotBlank()) "dashboard" else "onboarding") }

    when (screen) {
        "onboarding" -> OnboardingScreen(
            onRequestPermissions = onRequestPermissions,
            onRegistered = { newToken, mobile, serverUrl ->
                SecurePrefs.saveSession(ctx, newToken, mobile, serverUrl)
                token = newToken
                screen = "dashboard"
            },
            onGoLogin = { screen = "login" }
        )
        "login" -> LoginAndForgotScreen(
            onLoggedIn = { newToken, mobile, serverUrl ->
                SecurePrefs.saveSession(ctx, newToken, mobile, serverUrl)
                token = newToken
                screen = "dashboard"
            },
            onGoRegister = { screen = "onboarding" }
        )
        else -> UserDashboardScreen(
            onRequestPermissions = onRequestPermissions,
            onOpenShutdownGate = { ctx.startActivity(Intent(ctx, ShutdownAuthActivity::class.java)) },
            onLogout = {
                SecurePrefs.clearSession(ctx)
                token = ""
                screen = "login"
            }
        )
    }
}

@Composable
private fun OnboardingScreen(
    onRequestPermissions: () -> Unit,
    onRegistered: (token: String, mobile: String, serverUrl: String) -> Unit,
    onGoLogin: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(SecurePrefs.serverUrl(ctx)) }
    var fullName by remember { mutableStateOf("") }
    var mobile by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var parentMobile by remember { mutableStateOf("") }
    var parentOtp by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var otpSent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Shield, null, tint = AccentBlue, modifier = Modifier.size(36.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Mobile Guardian", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Anti-Theft & Shutdown Security Setup", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Navy900)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Device Info: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})", style = MaterialTheme.typography.labelMedium, color = AccentBlue)
                OutlinedTextField(serverUrl, { serverUrl = it }, label = { Text("Backend API URL") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(fullName, { fullName = it }, label = { Text("Full Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(mobile, { mobile = it }, label = { Text("Your Mobile Number") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(email, { email = it }, label = { Text("Email Address") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(parentMobile, { parentMobile = it }, label = { Text("Parent Mobile Number (Verified via OTP)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())

                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val res = GuardianApi.post(
                                serverUrl,
                                "/api/user/request-parent-verify-otp",
                                JSONObject().put("parentMobile", parentMobile)
                            )
                            busy = false
                            if (res.ok) {
                                otpSent = true
                                val preview = res.body.optString("devOtpPreview", "")
                                status = if (preview.isNotBlank()) "OTP sent (Dev preview: $preview)" else "OTP sent to parent mobile."
                            } else {
                                status = res.body.optString("error", "Failed to send OTP")
                            }
                        }
                    },
                    enabled = !busy && parentMobile.length >= 10,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (otpSent) "Resend Parent Verification OTP" else "Send Parent Verification OTP") }

                if (otpSent) {
                    OutlinedTextField(parentOtp, { parentOtp = it }, label = { Text("Enter 6-digit Parent OTP") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }

                OutlinedTextField(password, { password = it }, label = { Text("Strong Security Password (8+ chars, letters & numbers)") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(confirmPassword, { confirmPassword = it }, label = { Text("Confirm Security Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())

                OutlinedButton(onClick = onRequestPermissions, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Security, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Grant Camera, Location & Notification Permissions")
                }

                if (status.isNotBlank()) {
                    Text(status, color = AccentBlue, style = MaterialTheme.typography.bodySmall)
                }

                Button(
                    onClick = {
                        if (password != confirmPassword) {
                            status = "Passwords do not match."
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            val payload = JSONObject()
                                .put("fullName", fullName)
                                .put("mobileNumber", mobile)
                                .put("email", email)
                                .put("deviceManufacturer", Build.MANUFACTURER)
                                .put("deviceModel", Build.MODEL)
                                .put("androidVersion", Build.VERSION.RELEASE)
                                .put("parentMobile", parentMobile)
                                .put("parentVerifyOtp", parentOtp)
                                .put("password", password)
                            val res = GuardianApi.post(serverUrl, "/api/user/register", payload)
                            busy = false
                            if (res.ok) {
                                onRegistered(res.body.getString("token"), mobile, serverUrl)
                            } else {
                                status = res.body.optString("error", "Registration failed")
                            }
                        }
                    },
                    enabled = !busy && otpSent,
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                ) { Text("Complete Registration") }

                TextButton(onClick = onGoLogin, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Already registered? Sign In / Forgot Password")
                }
            }
        }
    }
}

@Composable
private fun LoginAndForgotScreen(
    onLoggedIn: (token: String, mobile: String, serverUrl: String) -> Unit,
    onGoRegister: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(SecurePrefs.serverUrl(ctx)) }
    var mobile by remember { mutableStateOf(SecurePrefs.mobile(ctx)) }
    var password by remember { mutableStateOf("") }
    var forgotMode by remember { mutableStateOf(false) }
    var otp by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Default.Shield, null, tint = AccentBlue, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(10.dp))
        Text(if (forgotMode) "Parent OTP Password Recovery" else "Mobile Guardian Sign In", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(serverUrl, { serverUrl = it }, label = { Text("Backend API URL") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(mobile, { mobile = it }, label = { Text("Registered User Mobile") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())

        if (!forgotMode) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(password, { password = it }, label = { Text("Security Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = {
                    scope.launch {
                        val res = GuardianApi.post(serverUrl, "/api/user/login", JSONObject().put("mobileNumber", mobile).put("password", password))
                        if (res.ok) onLoggedIn(res.body.getString("token"), mobile, serverUrl)
                        else status = res.body.optString("error", "Sign in failed")
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Sign In") }
            TextButton(onClick = { forgotMode = true; status = "" }) {
                Text("Forgot Password? (OTP sent ONLY to Parent Mobile)")
            }
            TextButton(onClick = onGoRegister) { Text("New device? Register here") }
        } else {
            Spacer(Modifier.height(8.dp))
            Text(
                "For your safety, the reset OTP is sent EXCLUSIVELY to the verified registered parent's mobile number.",
                style = MaterialTheme.typography.bodySmall,
                color = AccentBlue
            )
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val res = GuardianApi.post(serverUrl, "/api/auth/forgot-password/request-otp", JSONObject().put("userMobileNumber", mobile))
                        status = if (res.ok) {
                            val dev = res.body.optString("devOtpPreview", "")
                            res.body.optString("message") + if (dev.isNotBlank()) " (Dev OTP: $dev)" else ""
                        } else res.body.optString("error", "OTP request failed")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Send OTP to Parent's Mobile") }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(otp, { otp = it }, label = { Text("OTP received by Parent") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(newPw, { newPw = it }, label = { Text("New Strong Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(confirmPw, { confirmPw = it }, label = { Text("Confirm New Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    scope.launch {
                        val res = GuardianApi.post(
                            serverUrl,
                            "/api/auth/forgot-password/reset",
                            JSONObject().put("userMobileNumber", mobile).put("otp", otp).put("newPassword", newPw).put("confirmPassword", confirmPw)
                        )
                        status = res.body.optString("message", res.body.optString("error", "Done"))
                        if (res.ok) { forgotMode = false; password = "" }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Verify OTP & Reset Password") }
            TextButton(onClick = { forgotMode = false }) { Text("Back to Sign In") }
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(status, color = AccentBlue, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun UserDashboardScreen(
    onRequestPermissions: () -> Unit,
    onOpenShutdownGate: () -> Unit,
    onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var device by remember { mutableStateOf<JSONObject?>(null) }
    var events by remember { mutableStateOf(JSONArray()) }
    var message by remember { mutableStateOf("") }
    var disablePassword by remember { mutableStateOf("") }
    var showDisableDialog by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            val res = GuardianApi.get(SecurePrefs.serverUrl(ctx), "/api/user/dashboard", SecurePrefs.token(ctx))
            if (res.ok) {
                val dev = res.body.optJSONObject("device")
                device = dev
                dev?.let { SecurePrefs.setProtectionEnabledCache(ctx, it.optBoolean("protectionEnabled", true)) }
                events = res.body.optJSONArray("events") ?: JSONArray()
            } else {
                message = res.body.optString("error", "Could not sync dashboard")
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val hasCamera = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val hasLoc = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val enabled = device?.optBoolean("protectionEnabled", true) ?: true

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Mobile Guardian", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            IconButton(onClick = onLogout) { Icon(Icons.Default.Logout, "Sign out") }
        }

        // Protection Status Card
        Card(colors = CardDefaults.cardColors(containerColor = if (enabled) Navy800 else Navy900)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (enabled) "PROTECTION ACTIVE" else "PROTECTION DISABLED", color = if (enabled) SafeGreen else AlertRed, fontWeight = FontWeight.Bold)
                Text("Pairing Code for Parent App: ${device?.optString("pairingCode", "...")}", color = AccentBlue, fontWeight = FontWeight.Bold)
                Text("Registered Parent: ${device?.optString("parentMobile", "...")} (${if (device?.optBoolean("parentVerified") == true) "Verified" else "Unverified"})")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (enabled) showDisableDialog = true
                        else scope.launch {
                            GuardianApi.post(SecurePrefs.serverUrl(ctx), "/api/user/protection", JSONObject().put("enabled", true), SecurePrefs.token(ctx))
                            refresh()
                        }
                    }) { Text(if (enabled) "Disable Protection" else "Enable Protection") }
                    OutlinedButton(onClick = onOpenShutdownGate) { Text("Test Shutdown Gate") }
                }
            }
        }

        // Permissions & System Protection Card
        Card(colors = CardDefaults.cardColors(containerColor = Navy900)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("System Permissions & Shutdown Hooks", fontWeight = FontWeight.Bold, color = AccentBlue)
                Text("Location Permission: ${if (hasLoc) "GRANTED" else "MISSING"}", color = if (hasLoc) SafeGreen else AlertRed)
                Text("Camera Permission: ${if (hasCamera) "GRANTED" else "MISSING"}", color = if (hasCamera) SafeGreen else AlertRed)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRequestPermissions) { Text("Grant Runtime") }
                    OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Shutdown Guard") }
                }
                OutlinedButton(onClick = {
                    val comp = ComponentName(ctx, GuardianDeviceAdminReceiver::class.java)
                    ctx.startActivity(
                        Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                    )
                }, modifier = Modifier.fillMaxWidth()) { Text("Enable Device Admin (Wrong Lock PIN Guard)") }
                Text(
                    "Tip: Also enable your phone's built-in 'Require password to power off' in Samsung/Xiaomi/OnePlus/Realme Security settings for hardware-menu lock.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Activity History Card
        Card(colors = CardDefaults.cardColors(containerColor = Navy900)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Security Activity History (${events.length()})", fontWeight = FontWeight.Bold, color = AccentBlue)
                if (events.length() == 0) {
                    Text("No security alerts recorded yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    for (i in 0 until minOf(events.length(), 10)) {
                        val ev = events.getJSONObject(i)
                        HorizontalDivider(color = Navy800)
                        Text(ev.optString("title"), fontWeight = FontWeight.SemiBold)
                        Text("${ev.optString("createdAt")} • ${ev.optString("eventType")}", style = MaterialTheme.typography.bodySmall, color = AccentBlue)
                    }
                }
            }
        }

        if (message.isNotBlank()) Text(message, color = AlertRed)
    }

    if (showDisableDialog) {
        AlertDialog(
            onDismissRequest = { showDisableDialog = false },
            title = { Text("Enter Password to Disable Protection") },
            text = {
                OutlinedTextField(disablePassword, { disablePassword = it }, label = { Text("Security Password") }, visualTransformation = PasswordVisualTransformation())
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = GuardianApi.post(
                            SecurePrefs.serverUrl(ctx),
                            "/api/user/protection",
                            JSONObject().put("enabled", false).put("password", disablePassword),
                            SecurePrefs.token(ctx)
                        )
                        if (res.ok) { showDisableDialog = false; disablePassword = ""; refresh() }
                        else message = res.body.optString("error", "Wrong password")
                    }
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { showDisableDialog = false }) { Text("Cancel") } }
        )
    }
}

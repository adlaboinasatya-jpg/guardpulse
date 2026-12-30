package com.mobileguardian.parent.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mobileguardian.parent.data.ParentApi
import com.mobileguardian.parent.data.ParentSecurePrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val ParentColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    secondary = Color(0xFF10B981),
    error = Color(0xFFEF4444),
    background = Color(0xFF050D1E),
    surface = Color(0xFF0C1A34),
    surfaceVariant = Color(0xFF14284E)
)

class ParentMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = ParentColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF050D1E)) {
                    ParentAppRoot()
                }
            }
        }
    }
}

@Composable
private fun ParentAppRoot() {
    val ctx = LocalContext.current
    var token by remember { mutableStateOf(ParentSecurePrefs.token(ctx)) }
    if (token.isBlank()) {
        ParentAuthScreen(onAuth = { newToken, url, mobile ->
            ParentSecurePrefs.saveSession(ctx, newToken, url, mobile)
            token = newToken
        })
    } else {
        ParentDashboardScreen(onLogout = {
            ParentSecurePrefs.clear(ctx)
            token = ""
        })
    }
}

@Composable
private fun ParentAuthScreen(onAuth: (token: String, url: String, mobile: String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var isRegister by remember { mutableStateOf(true) }
    var serverUrl by remember { mutableStateOf(ParentSecurePrefs.serverUrl(ctx)) }
    var fullName by remember { mutableStateOf("") }
    var mobile by remember { mutableStateOf(ParentSecurePrefs.mobile(ctx)) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.AdminPanelSettings, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(8.dp))
        Text("Mobile Guardian Parent", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Authorized Family Monitoring Dashboard", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(serverUrl, { serverUrl = it }, label = { Text("Backend API URL") }, modifier = Modifier.fillMaxWidth())
        if (isRegister) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(fullName, { fullName = it }, label = { Text("Parent Full Name") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(email, { email = it }, label = { Text("Parent Email") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(mobile, { mobile = it }, label = { Text("Registered Parent Mobile Number") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(password, { password = it }, label = { Text("Password (8+ chars, letters & numbers)") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = {
                scope.launch {
                    val path = if (isRegister) "/api/parent/register" else "/api/parent/login"
                    val payload = JSONObject().put("mobileNumber", mobile).put("password", password)
                    if (isRegister) payload.put("fullName", fullName).put("email", email)
                    val res = ParentApi.post(serverUrl, path, payload)
                    if (res.ok) onAuth(res.body.getString("token"), serverUrl, mobile)
                    else status = res.body.optString("error", "Authentication failed")
                }
            },
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) { Text(if (isRegister) "Register Parent Account" else "Sign In") }
        TextButton(onClick = { isRegister = !isRegister }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(if (isRegister) "Already have an account? Sign In" else "Need an account? Register")
        }
        if (status.isNotBlank()) Text(status, color = Color(0xFFEF4444), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ParentDashboardScreen(onLogout: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val url = ParentSecurePrefs.serverUrl(ctx)
    val token = ParentSecurePrefs.token(ctx)

    var pairingCode by remember { mutableStateOf("") }
    var devices by remember { mutableStateOf(JSONArray()) }
    var events by remember { mutableStateOf(JSONArray()) }
    var notifications by remember { mutableStateOf(JSONArray()) }
    var status by remember { mutableStateOf("") }

    suspend fun sync() {
        val res = ParentApi.get(url, "/api/parent/dashboard", token)
        if (res.ok) {
            devices = res.body.optJSONArray("devices") ?: JSONArray()
            events = res.body.optJSONArray("events") ?: JSONArray()
            notifications = res.body.optJSONArray("notifications") ?: JSONArray()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            sync()
            delay(8_000L)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Parent Monitor", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Row {
                IconButton(onClick = { scope.launch { sync() } }) { Icon(Icons.Default.Refresh, "Refresh") }
                IconButton(onClick = onLogout) { Icon(Icons.Default.Logout, "Sign out") }
            }
        }

        // Link Device Card
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1A34))) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Connect Protected Device", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        pairingCode,
                        { pairingCode = it.uppercase() },
                        label = { Text("Pairing Code (MG-XXXXXX)") },
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        scope.launch {
                            val res = ParentApi.post(url, "/api/parent/link-device", JSONObject().put("pairingCode", pairingCode), token)
                            status = if (res.ok) { pairingCode = ""; sync(); "Device linked securely." }
                            else res.body.optString("error", "Linking failed")
                        }
                    }) { Text("Link") }
                }
                if (status.isNotBlank()) Text(status, color = Color(0xFF38BDF8), style = MaterialTheme.typography.bodySmall)
            }
        }

        // Connected Devices
        for (i in 0 until devices.length()) {
            val d = devices.getJSONObject(i)
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14284E))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(d.optString("fullName"), fontWeight = FontWeight.Bold)
                    Text("${d.optString("deviceManufacturer")} ${d.optString("deviceModel")} • Android ${d.optString("androidVersion")}", style = MaterialTheme.typography.bodySmall)
                    Text("Mobile: ${d.optString("mobileNumber")} • Status: ${if (d.optBoolean("protectionEnabled")) "PROTECTED" else "DISABLED"}", color = if (d.optBoolean("protectionEnabled")) Color(0xFF10B981) else Color(0xFFEF4444), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Security Events (with authenticated front/rear camera image loading + Google Maps)
        Text("Security Alerts & History (${events.length()})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (events.length() == 0) {
            Text("No unauthorized shutdown or password alerts yet.", style = MaterialTheme.typography.bodySmall)
        }
        for (i in 0 until events.length()) {
            val ev = events.getJSONObject(i)
            SecurityEventCard(baseUrl = url, token = token, event = ev, onOpenMaps = { mapsUrl ->
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(mapsUrl)))
            })
        }

        // Notifications / OTP & Password-Change Audit
        if (notifications.length() > 0) {
            Text("Notifications Log (${notifications.length()})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            for (i in 0 until minOf(notifications.length(), 10)) {
                val n = notifications.getJSONObject(i)
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1A34))) {
                    Column(Modifier.padding(12.dp)) {
                        Text(n.optString("title"), fontWeight = FontWeight.SemiBold, color = Color(0xFF38BDF8))
                        Text(n.optString("body"), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityEventCard(
    baseUrl: String,
    token: String,
    event: JSONObject,
    onOpenMaps: (String) -> Unit
) {
    val frontUrl = event.optString("frontImageUrl", "")
    val rearUrl = event.optString("rearImageUrl", "")
    val mapsUrl = event.optString("mapsUrl", "")
    var frontBmp by remember(frontUrl) { mutableStateOf<Bitmap?>(null) }
    var rearBmp by remember(rearUrl) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(frontUrl, rearUrl) {
        if (frontUrl.isNotBlank() && frontUrl != "null") {
            frontBmp = ParentApi.fetchProtectedBitmap(baseUrl, frontUrl, token)
        }
        if (rearUrl.isNotBlank() && rearUrl != "null") {
            rearBmp = ParentApi.fetchProtectedBitmap(baseUrl, rearUrl, token)
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1A34))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(event.optString("title"), fontWeight = FontWeight.Bold, color = Color(0xFFEF4444))
            Text(event.optString("message"), style = MaterialTheme.typography.bodySmall)
            Text("Event Time: ${event.optString("createdAt")} • Battery: ${event.optInt("batteryPct", -1)}%", style = MaterialTheme.typography.labelSmall, color = Color(0xFF38BDF8))

            if (frontBmp != null || rearBmp != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    frontBmp?.let { bmp ->
                        Column(Modifier.weight(1f)) {
                            Text("Front Camera", style = MaterialTheme.typography.labelSmall)
                            Image(bmp.asImageBitmap(), "Front", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(140.dp))
                        }
                    }
                    rearBmp?.let { bmp ->
                        Column(Modifier.weight(1f)) {
                            Text("Rear Camera", style = MaterialTheme.typography.labelSmall)
                            Image(bmp.asImageBitmap(), "Rear", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(140.dp))
                        }
                    }
                }
            }

            if (mapsUrl.isNotBlank() && mapsUrl != "null") {
                Button(onClick = { onOpenMaps(mapsUrl) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.LocationOn, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Open Event Location in Google Maps")
                }
            }
        }
    }
}

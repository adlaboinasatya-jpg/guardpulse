package com.mobileguardian.user.security

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class DeviceSnapshot(
    val latitude: Double?,
    val longitude: Double?,
    val accuracyMeters: Float?,
    val batteryPct: Int
)

object LocationHelper {
    @SuppressLint("MissingPermission")
    suspend fun getSnapshot(context: Context): DeviceSnapshot {
        val battery = readBatteryPct(context)
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            return DeviceSnapshot(null, null, null, battery)
        }

        val fused = LocationServices.getFusedLocationProviderClient(context)
        return suspendCancellableCoroutine { cont ->
            fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        cont.resume(DeviceSnapshot(loc.latitude, loc.longitude, loc.accuracy, battery))
                    } else {
                        fused.lastLocation
                            .addOnSuccessListener { last ->
                                cont.resume(DeviceSnapshot(last?.latitude, last?.longitude, last?.accuracy, battery))
                            }
                            .addOnFailureListener {
                                cont.resume(DeviceSnapshot(null, null, null, battery))
                            }
                    }
                }
                .addOnFailureListener {
                    cont.resume(DeviceSnapshot(null, null, null, battery))
                }
        }
    }

    fun readBatteryPct(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }
}

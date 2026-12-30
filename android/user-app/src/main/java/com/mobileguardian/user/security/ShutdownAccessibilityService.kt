package com.mobileguardian.user.security

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mobileguardian.user.data.SecurePrefs
import com.mobileguardian.user.ui.ShutdownAuthActivity

/**
 * System-level AccessibilityService integration for Shutdown Password Protection.
 * Monitors system UI Global Actions / Power Menu dialogs ("Power off", "Shut down", "Restart")
 * and presents Mobile Guardian's password gate BEFORE the user can complete power-off.
 *
 * NOTE: Standard unrooted Android cannot intercept a 10+ second hardware force-off; pair this
 * with OEM "Require password to power off" settings for maximum hardware-level defense.
 */
class ShutdownAccessibilityService : AccessibilityService() {

    private var lastLaunchMs = 0L

    private val systemPowerPackages = setOf(
        "com.android.systemui",
        "android",
        "com.samsung.android.globalactions",
        "com.miui.powerkeeper",
        "com.oplus.globalactions",
        "com.coloros.globalactions"
    )

    private val powerKeywords = listOf("power off", "shut down", "turn off", "restart", "emergency mode")

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!SecurePrefs.isProtectionEnabledCache(this)) return
        if (SecurePrefs.token(this).isBlank()) return
        if (SecurePrefs.isShutdownTemporarilyAuthorized(this)) return

        val pkg = event.packageName?.toString()?.lowercase().orEmpty()
        if (pkg !in systemPowerPackages && !pkg.contains("globalactions") && !pkg.contains("powermenu")) {
            return
        }

        val root = rootInActiveWindow ?: return
        val visibleText = collectText(root).lowercase()
        val looksLikePowerMenu = powerKeywords.count { visibleText.contains(it) } >= 2 ||
            (visibleText.contains("power off") && visibleText.contains("restart"))

        val now = System.currentTimeMillis()
        if (looksLikePowerMenu && now - lastLaunchMs > 3000L) {
            lastLaunchMs = now
            // Collapse power dialog with BACK then show Mobile Guardian Shutdown Password Screen
            performGlobalAction(GLOBAL_ACTION_BACK)
            val intent = Intent(this, ShutdownAuthActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
        }
    }

    private fun collectText(node: AccessibilityNodeInfo?, depth: Int = 0): String {
        if (node == null || depth > 5) return ""
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(' ') }
        node.contentDescription?.let { sb.append(it).append(' ') }
        for (i in 0 until node.childCount) {
            sb.append(collectText(node.getChild(i), depth + 1))
        }
        return sb.toString()
    }

    override fun onInterrupt() = Unit
}

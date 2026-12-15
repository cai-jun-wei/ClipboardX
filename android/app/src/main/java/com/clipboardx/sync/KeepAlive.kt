package com.clipboardx.sync

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils

/** State of the accessibility-based background capture, as Settings shows it. */
enum class A11yCaptureState {
    /** Enabled in system settings and bound in our process. */
    Running,
    /** Enabled in system settings but not bound (app was killed, the system is re-binding). */
    EnabledNotRunning,
    /** Was running, then disappeared from the enabled list without the user turning it off (MagicOS/EMUI cleanup). */
    DroppedBySystem,
    Off,
}

/** Accessibility status, battery-optimization exemption and Honor/Huawei launch management. */
object KeepAlive {
    fun a11yComponent(context: Context) = ComponentName(context, ClipCaptureAccessibilityService::class.java)

    /** Reads Settings.Secure ENABLED_ACCESSIBILITY_SERVICES (no permission needed). */
    fun isA11yEnabledInSettings(context: Context): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull() ?: return false
        val me = a11yComponent(context)
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        for (entry in splitter) {
            val cn = ComponentName.unflattenFromString(entry) ?: continue
            if (cn == me) return true
        }
        return false
    }

    fun a11yState(context: Context): A11yCaptureState {
        val enabled = isA11yEnabledInSettings(context)
        return when {
            enabled && ClipCaptureAccessibilityService.running -> A11yCaptureState.Running
            enabled -> A11yCaptureState.EnabledNotRunning
            App.prefs.a11yCaptureExpected -> A11yCaptureState.DroppedBySystem
            else -> A11yCaptureState.Off
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val tries = listOf(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in tries) if (start(context, i)) return
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** Asks the system to exempt ClipboardX from battery optimization (needs REQUEST_IGNORE_BATTERY_OPTIMIZATIONS). */
    fun requestIgnoreBatteryOptimizations(context: Context) {
        val tries = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            appDetails(context),
        )
        for (i in tries) if (start(context, i)) return
    }

    val isHonorOrHuawei: Boolean
        get() {
            val m = (Build.MANUFACTURER.orEmpty() + " " + Build.BRAND.orEmpty()).lowercase()
            return "honor" in m || "huawei" in m
        }

    /**
     * Honor (MagicOS) / Huawei (EMUI, HarmonyOS) "App launch" management screens, newest first.
     * Some builds guard these with a signature permission and throw SecurityException; every
     * attempt is wrapped and the last resort is the app's own details page.
     */
    val LAUNCH_MANAGEMENT_COMPONENTS: List<ComponentName> = listOf(
        ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.hihonor.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
    )

    /** Opens the launch-management screen; falls back to 手机管家's home, then the app details page. */
    fun openLaunchManagement(context: Context) {
        for (cn in LAUNCH_MANAGEMENT_COMPONENTS) {
            if (start(context, Intent().setComponent(cn))) return
        }
        for (pkg in listOf("com.hihonor.systemmanager", "com.huawei.systemmanager")) {
            val launch = runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (launch != null && start(context, launch)) return
        }
        start(context, appDetails(context))
    }

    fun appDetails(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    private fun start(context: Context, intent: Intent): Boolean = try {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (e: Exception) {
        // ActivityNotFoundException, or SecurityException on builds that guard the screen.
        false
    }
}

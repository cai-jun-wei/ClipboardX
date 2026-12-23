package com.clipboardx.sync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.clipboardx.sync.ui.A11yOffDialog
import com.clipboardx.sync.ui.ClipboardXTheme
import com.clipboardx.sync.ui.UpdateDialog
import com.clipboardx.sync.ui.DetailScreen
import com.clipboardx.sync.ui.HomeScreen
import com.clipboardx.sync.ui.SettingsHost
import com.clipboardx.sync.ui.SettingsScreen
import com.clipboardx.sync.vault.VaultAuth
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** History, vault and settings. A FragmentActivity so BiometricPrompt can attach to it. */
class MainActivity : FragmentActivity(), SettingsHost {
    private var checkedOnFocus = false
    private var droppedHintShown = false
    private var a11yPrompt by mutableStateOf<A11yCaptureState?>(null)
    private var updatePrompt by mutableStateOf<Updater.Release?>(null)
    private var lastUpdateCheck = 0L
    private var exportCallback: ((Uri) -> Unit)? = null
    private var importCallback: ((Uri) -> Unit)? = null
    private val localeTick = mutableIntStateOf(0)

    private sealed class Screen {
        data object Home : Screen()
        data class Detail(val id: Long) : Screen()
        data object Settings : Screen()
    }

    private var screen by mutableStateOf<Screen>(Screen.Home)

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { exportCallback?.invoke(it) }
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importCallback?.invoke(it) }
    }
    private var mediaCallback: ((MediaAccess) -> Unit)? = null
    private val mediaLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mediaCallback?.invoke(ScreenshotSync.access(this))
        mediaCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.init(this)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        applyServices()
        setContent {
            val prefs = App.prefs
            val v by prefs.version.collectAsState()
            val tick = localeTick.intValue
            CompositionLocalProvider(LocalI18nTick provides v * 31 + tick) {
                ClipboardXTheme(prefs.themeMode, prefs.darkTheme, prefs.lightTheme, prefs.fontScale) {
                    when (val s = screen) {
                        Screen.Home -> HomeScreen(
                            onOpenDetail = { screen = Screen.Detail(it) },
                            onOpenSettings = { screen = Screen.Settings },
                            onUnlockVault = { unlockVault { } },
                            onCopyAndReturn = { moveTaskToBack(true) },
                        )
                        is Screen.Detail -> {
                            BackHandler { screen = Screen.Home }
                            DetailScreen(s.id, onBack = { screen = Screen.Home }, onCopyAndReturn = { screen = Screen.Home; moveTaskToBack(true) })
                        }
                        Screen.Settings -> SettingsScreen(this, onBack = { screen = Screen.Home })
                    }
                    a11yPrompt?.let { st ->
                        A11yOffDialog(st, onFix = { a11yPrompt = null; KeepAlive.openAccessibilitySettings(this) }, onDismiss = { a11yPrompt = null })
                    }
                    if (a11yPrompt == null) updatePrompt?.let { r -> UpdateDialog(r, onDismiss = { updatePrompt = null }) }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        SyncRepository.hold("ui")
        checkedOnFocus = false
        // Every time the app comes to the front: warn when background capture is not running
        // (phone → PC sync silently stops), and look for a new release (at most every 10 min).
        val st = KeepAlive.a11yState(this)
        a11yPrompt = if (App.prefs.isPaired && App.prefs.autoSendOnOpen && st != A11yCaptureState.Running) st else null
        droppedHintShown = true
        val now = System.currentTimeMillis()
        if (now - lastUpdateCheck > 10 * 60_000L) {
            lastUpdateCheck = now
            lifecycleScope.launch {
                runCatching { Updater.latest() }.onSuccess { r ->
                    if (Updater.isNewer(r) && r.version != App.prefs.ignoredUpdateVersion) updatePrompt = r
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        App.vault.isUnlocked()
        // Coming back from the overlay permission screen.
        if (App.prefs.bubbleEnabled) applyServices()
        // MagicOS / EMUI often switch the capture accessibility service off when they kill the app.
        if (!droppedHintShown && KeepAlive.a11yState(this) == A11yCaptureState.DroppedBySystem) {
            droppedHintShown = true
            App.toast(I18n.t("toast.a11y_dropped"))
        }
    }

    override fun onStop() {
        SyncRepository.release("ui")
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 打开 App 时把剪贴板记入历史（Android 10+ 获得焦点后才能读）；新内容按设置发送到其他设备
        if (!hasFocus || checkedOnFocus) return
        checkedOnFocus = true
        val prefs = App.prefs
        if (!prefs.captureOnOpen && !(prefs.isPaired && prefs.autoSendOnOpen)) return
        val ctx = this
        lifecycleScope.launch {
            if (prefs.captureOnOpen) {
                val o = Capture.captureClipboard(ctx, null, send = prefs.isPaired && prefs.autoSendOnOpen)
                if (o is Capture.Outcome.Saved && o.sent != null) App.toast(o.sent)
            } else {
                SyncRepository.sendClipboard(ctx, onlyIfNew = true)?.let { App.toast(it) }
            }
        }
    }

    // ---------------- SettingsHost ----------------

    override fun applyServices() {
        val p = App.prefs
        if (p.backgroundSync && (p.isPaired || Build.VERSION.SDK_INT < 29)) SyncService.start(this) else SyncService.stop(this)
        if (p.bubbleEnabled && Settings.canDrawOverlays(this)) BubbleService.start(this) else BubbleService.stop(this)
    }

    override fun onLocaleChanged() {
        localeTick.intValue++
        applyServices()
    }

    override fun pickExport(onUri: (Uri) -> Unit) {
        exportCallback = onUri
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())
        exportLauncher.launch("clipboardx-$stamp.cbx")
    }

    override fun pickImport(onUri: (Uri) -> Unit) {
        importCallback = onUri
        importLauncher.launch(arrayOf("*/*"))
    }

    override fun unlockVault(onResult: (Boolean) -> Unit) = VaultAuth.unlock(this, onResult)

    override fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    override fun openOverlayPermission() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    override fun isAutofillEnabled(): Boolean =
        getSystemService(AutofillManager::class.java)?.hasEnabledAutofillServices() == true

    override fun accessibilityCaptureState(): A11yCaptureState = KeepAlive.a11yState(this)

    override fun openAccessibilitySettings() = KeepAlive.openAccessibilitySettings(this)

    override fun isIgnoringBatteryOptimizations(): Boolean = KeepAlive.isIgnoringBatteryOptimizations(this)

    override fun requestIgnoreBatteryOptimizations() = KeepAlive.requestIgnoreBatteryOptimizations(this)

    override fun openLaunchManagement() = KeepAlive.openLaunchManagement(this)

    override fun openAppDetails() {
        runCatching { startActivity(KeepAlive.appDetails(this)) }
    }

    override fun screenshotAccess(): MediaAccess = ScreenshotSync.access(this)

    override fun requestScreenshotAccess(onResult: (MediaAccess) -> Unit) {
        mediaCallback = onResult
        mediaLauncher.launch(ScreenshotSync.permissionsToRequest())
    }

    override fun openAutofillSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
}

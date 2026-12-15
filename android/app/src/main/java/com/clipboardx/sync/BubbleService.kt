package com.clipboardx.sync

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.clipboardx.sync.ui.ClipboardXTheme
import com.clipboardx.sync.ui.HomeScreen
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Opt-in floating bubble (SYSTEM_ALERT_WINDOW) — the Android stand-in for the desktop's
 * capsule / hotkey panel. Tapping it opens a focusable compact history panel over the current
 * app; because the panel window takes focus, Android 10+ lets ClipboardX read the clipboard
 * at that moment, so the latest copy is captured before the list shows. Tapping a clip copies
 * it and collapses the panel.
 */
class BubbleService : LifecycleService(), SavedStateRegistryOwner, ViewModelStoreOwner {
    private val savedState = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    private lateinit var wm: WindowManager
    private var bubble: View? = null
    private var panel: View? = null

    override fun onCreate() {
        savedState.performAttach()
        savedState.performRestore(null)
        super.onCreate()
        App.init(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startAsForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        showBubble()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, I18n.t("notif.bubble_channel"), NotificationManager.IMPORTANCE_MIN))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, BubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(I18n.t("settings.general.bubble"))
            .setContentText(I18n.t("notif.bubble_running"))
            .setContentIntent(stop)
            .setOngoing(true)
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            App.prefs.bubbleEnabled = false
            stopSelf()
        }
        return START_STICKY
    }

    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val size = dp(52)
        val view = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            elevation = dp(6).toFloat()
            contentDescription = I18n.t("bubble.title")
        }
        val lp = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val screenW = resources.displayMetrics.widthPixels
            x = App.prefs.bubbleX.takeIf { it >= 0 } ?: (screenW - size)
            y = App.prefs.bubbleY
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { v, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; startX = lp.x; startY = lp.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    lp.x = startX + dx.toInt()
                    lp.y = startY + dy.toInt()
                    runCatching { wm.updateViewLayout(v, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        // Snap to the nearest screen edge, like the desktop capsule's edge snap.
                        val screenW = resources.displayMetrics.widthPixels
                        lp.x = if (lp.x + size / 2 < screenW / 2) 0 else screenW - size
                        runCatching { wm.updateViewLayout(v, lp) }
                        App.prefs.bubbleX = lp.x
                        App.prefs.bubbleY = lp.y
                    } else {
                        togglePanel()
                    }
                }
            }
            true
        }
        wm.addView(view, lp)
        bubble = view
    }

    private fun togglePanel() {
        if (panel != null) hidePanel() else showPanel()
    }

    private fun showPanel() {
        val compose = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@BubbleService)
            setViewTreeSavedStateRegistryOwner(this@BubbleService)
            setViewTreeViewModelStoreOwner(this@BubbleService)
            setContent {
                val v by App.prefs.version.collectAsState()
                v.let { }
                CompositionLocalProvider(com.clipboardx.sync.LocalI18nTick provides v) {
                    ClipboardXTheme(App.prefs.themeMode, App.prefs.darkTheme, App.prefs.lightTheme, App.prefs.fontScale) {
                        Surface(shape = RoundedCornerShape(14.dp), color = com.clipboardx.sync.ui.LocalCx.current.bgWindow, shadowElevation = 12.dp) {
                            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(I18n.t("bubble.title"), fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = com.clipboardx.sync.ui.LocalCx.current.textPrimary, modifier = Modifier.weight(1f))
                                    TextButton(onClick = {
                                        hidePanel()
                                        startActivity(Intent(this@BubbleService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    }) { Text(I18n.t("bubble.open_app")) }
                                    TextButton(onClick = { hidePanel() }) { Text(I18n.t("bubble.close")) }
                                }
                                HomeScreen(
                                    onOpenDetail = {},
                                    onOpenSettings = {},
                                    onUnlockVault = {
                                        hidePanel()
                                        startActivity(Intent(this@BubbleService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    },
                                    compact = true,
                                    onCopied = { hidePanel() },
                                )
                            }
                        }
                    }
                }
            }
        }
        // Focusable so the search field can take input and so Android 10+ grants clipboard reads.
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            dimAmount = 0.3f
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            horizontalMargin = 0.04f
        }
        compose.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) hidePanel()
            false
        }
        wm.addView(compose, lp)
        panel = compose
        compose.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
            if (hasFocus && App.prefs.captureOnOpen) {
                lifecycleScope.launch {
                    Capture.captureClipboard(this@BubbleService, null, send = App.prefs.autoSendOnOpen)
                }
            }
        }
    }

    private fun hidePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
    }

    override fun onDestroy() {
        hidePanel()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        viewModelStore.clear()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "bubble"
        private const val NOTIF_ID = 2
        private const val ACTION_STOP = "com.clipboardx.sync.BUBBLE_STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, BubbleService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BubbleService::class.java))
        }
    }

    @Suppress("unused")
    private val lifecycleState: Lifecycle.State get() = lifecycle.currentState
}

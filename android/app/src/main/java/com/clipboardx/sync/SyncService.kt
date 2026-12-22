package com.clipboardx.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 前台服务：常驻通知（带“记录剪贴板”按钮），保持 WebSocket 连接以便实时接收其他设备的内容，
 * 并监听剪贴板变化——Android 9 及以下可以在后台直接读到并记入历史；
 * Android 10+ 系统不允许后台读取，监听回调里读不到内容时什么也不做。
 */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private lateinit var screenshots: ScreenshotSync
    private val main = Handler(Looper.getMainLooper())
    private var screenReceiver: BroadcastReceiver? = null
    /** Battery: the live connection and the screenshot watcher only run while the screen is on. */
    private var idle = false
    private val goIdle = Runnable {
        if (idle) return@Runnable
        idle = true
        SyncRepository.release(HOLDER)
        if (::screenshots.isInitialized) screenshots.stop()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        App.init(this)
        createChannel()
        val n = buildNotification(I18n.t("notif.running"), null)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        SyncRepository.hold(HOLDER)
        registerClipListener()
        screenshots = ScreenshotSync(this, scope)
        registerScreenReceiver()
        if (getSystemService(PowerManager::class.java)?.isInteractive == false) {
            main.postDelayed(goIdle, IDLE_DELAY_MS)
        }
        // Follows the settings toggle and pairing while the service runs.
        scope.launch {
            App.prefs.version.collect { updateScreenshotWatcher() }
        }
        scope.launch {
            combine(SyncRepository.status, SyncRepository.latestRemote) { st, item -> st to item }
                .collect { (st, item) ->
                    val prefs = App.prefs
                    val title = if (!prefs.isPaired) {
                        I18n.t("notif.running")
                    } else {
                        when (st) {
                            SyncStatus.Connected -> I18n.t("notif.connected", "code" to prefs.pairCode)
                            SyncStatus.Connecting -> I18n.t("notif.connecting")
                            SyncStatus.Disconnected -> I18n.t("notif.disconnected")
                            is SyncStatus.Error -> I18n.t("notif.error")
                        }
                    }
                    val body = item?.let {
                        val what = if (it.isImage) I18n.t("common.image") else it.text.orEmpty().take(80)
                        I18n.t("notif.from", "device" to it.deviceName.ifBlank { I18n.t("common.other_device") }, "what" to what)
                    }
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, buildNotification(title, body))
                }
        }
    }

    private fun registerClipListener() {
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            if (!App.prefs.captureOnOpen) return@OnPrimaryClipChangedListener
            scope.launch {
                // Succeeds only where the OS allows background reads (Android 9 and older).
                val outcome = Capture.captureClipboard(this@SyncService, null, send = App.prefs.autoSendOnOpen)
                if (outcome is Capture.Outcome.Saved && outcome.sent != null) App.toast(outcome.sent)
            }
        }
        cm.addPrimaryClipChangedListener(l)
        clipListener = l
    }

    private fun registerScreenReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        main.removeCallbacks(goIdle)
                        main.postDelayed(goIdle, IDLE_DELAY_MS)
                    }
                    Intent.ACTION_SCREEN_ON -> wake()
                }
            }
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        // System broadcasts: no export flag needed, but API 33+ wants one stated.
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(r, f)
        screenReceiver = r
    }

    /** Screen back on: reconnect (the socket's onOpen catches up on what came in meanwhile). */
    private fun wake() {
        main.removeCallbacks(goIdle)
        if (!idle) return
        idle = false
        SyncRepository.hold(HOLDER)
        updateScreenshotWatcher()
    }

    private fun updateScreenshotWatcher() {
        val p = App.prefs
        val want = !idle && p.autoSyncScreenshots && p.isPaired && ScreenshotSync.access(this) != MediaAccess.Denied
        if (want) screenshots.start() else screenshots.stop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Called again by applyServices(), e.g. right after the photo permission was granted.
        if (::screenshots.isInitialized) updateScreenshotWatcher()
        return START_STICKY
    }

    override fun onDestroy() {
        clipListener?.let { getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(it) }
        main.removeCallbacks(goIdle)
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        if (::screenshots.isInitialized) screenshots.stop()
        SyncRepository.release(HOLDER)
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, I18n.t("notif.channel"), NotificationManager.IMPORTANCE_LOW).apply {
            description = I18n.t("notif.channel_desc")
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, body: String?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val capture = PendingIntent.getActivity(
            this, 1,
            Intent(this, SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(body ?: I18n.t("notif.hint"))
            .setContentIntent(open)
            .addAction(0, I18n.t("notif.capture"), capture)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val NOTIF_ID = 1
        private const val HOLDER = "service"
        /** Grace period after the screen turns off before the connection is dropped. */
        private const val IDLE_DELAY_MS = 60_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SyncService::class.java))
        }
    }
}

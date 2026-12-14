package com.clipboardx.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 前台服务：常驻通知，保持 WebSocket 连接以便实时接收其他设备的内容 */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val n = buildNotification("正在连接…", null)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        SyncRepository.hold(HOLDER)
        scope.launch {
            combine(SyncRepository.status, SyncRepository.latestRemote) { st, item -> st to item }
                .collect { (st, item) ->
                    val title = when (st) {
                        SyncStatus.Connected -> "已连接 · 匹配码 ${SyncRepository.prefs.pairCode}"
                        SyncStatus.Connecting -> "正在连接…"
                        SyncStatus.Disconnected -> "未连接"
                        is SyncStatus.Error -> "连接出错，稍后自动重试"
                    }
                    val body = item?.let {
                        val what = if (it.isImage) "[图片]" else it.text.orEmpty().take(80)
                        "来自 ${it.deviceName.ifBlank { "其他设备" }}：$what"
                    }
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, buildNotification(title, body))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        SyncRepository.release(HOLDER)
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "剪贴板同步", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持与其他设备的连接"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, body: String?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val send = PendingIntent.getActivity(
            this, 1,
            Intent(this, SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(body ?: "复制后点“发送剪贴板”，或在分享菜单选 ClipboardX")
            .setContentIntent(open)
            .addAction(0, "发送剪贴板", send)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val NOTIF_ID = 1
        private const val HOLDER = "service"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SyncService::class.java))
        }
    }
}

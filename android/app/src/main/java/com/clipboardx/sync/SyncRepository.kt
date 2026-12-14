package com.clipboardx.sync

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.File

sealed class SyncStatus {
    data object Disconnected : SyncStatus()
    data object Connecting : SyncStatus()
    data object Connected : SyncStatus()
    data class Error(val message: String) : SyncStatus()
}

/**
 * 同步核心：维护 WebSocket 连接、历史列表、图片缓存，以及收发剪贴板。
 * 界面和后台服务各自“持有”连接，两者都释放后才断开。
 */
@SuppressLint("StaticFieldLeak")
object SyncRepository {
    private lateinit var ctx: Context
    lateinit var prefs: Prefs
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    private val _items = MutableStateFlow<List<SyncItem>>(emptyList())
    val items: StateFlow<List<SyncItem>> = _items
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Disconnected)
    val status: StateFlow<SyncStatus> = _status
    private val _latest = MutableStateFlow<SyncItem?>(null)
    /** 最近一条来自其他设备的内容，后台通知用 */
    val latestRemote: StateFlow<SyncItem?> = _latest

    private val holders = mutableSetOf<String>()
    private var socket: WebSocket? = null
    private var loopJob: Job? = null
    private var generation = 0

    fun init(context: Context) {
        ctx = context.applicationContext
        prefs = Prefs(ctx)
    }

    private fun api() = Api(prefs.serverUrl, prefs.pairCode)

    @Synchronized
    fun hold(who: String) {
        holders.add(who)
        ensureConnected()
    }

    @Synchronized
    fun release(who: String) {
        holders.remove(who)
        if (holders.isEmpty()) disconnect()
    }

    /** 修改服务器或匹配码后调用 */
    @Synchronized
    fun reconnect() {
        disconnect()
        _items.value = emptyList()
        ensureConnected()
    }

    @Synchronized
    private fun ensureConnected() {
        if (holders.isEmpty() || !prefs.isPaired || loopJob?.isActive == true) return
        val gen = ++generation
        loopJob = scope.launch { connectLoop(gen) }
    }

    @Synchronized
    private fun disconnect() {
        generation++
        loopJob?.cancel()
        loopJob = null
        socket?.close(1000, "bye")
        socket = null
        _status.value = SyncStatus.Disconnected
    }

    private suspend fun connectLoop(gen: Int) {
        var backoff = 2_000L
        while (gen == generation) {
            _status.value = SyncStatus.Connecting
            val closed = kotlinx.coroutines.CompletableDeferred<String?>()
            val ws = api().openSocket(prefs.deviceId, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (gen != generation) return
                    _status.value = SyncStatus.Connected
                    scope.launch { refresh() }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (gen != generation || text == "pong") return
                    runCatching {
                        val o = JSONObject(text)
                        if (o.optString("type") == "item") onItem(SyncItem.fromJson(o.getJSONObject("item")))
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    closed.complete(null)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    closed.complete(t.message ?: t.javaClass.simpleName)
                }
            })
            socket = ws
            // 应用层心跳：服务器对 "ping" 自动回 "pong"，不会唤醒 Durable Object
            val pinger = scope.launch {
                while (true) {
                    delay(30_000)
                    if (!ws.send("ping")) break
                }
            }
            val err = closed.await()
            pinger.cancel()
            if (gen != generation) return
            _status.value = if (err != null) SyncStatus.Error(err) else SyncStatus.Disconnected
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    /** 拉取服务器上的最近记录 */
    suspend fun refresh(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val list = api().list(0, 100)
            _items.value = list.sortedByDescending { it.id }
        }
    }

    private fun onItem(item: SyncItem) {
        val cur = _items.value
        if (cur.any { it.id == item.id }) return
        _items.value = (listOf(item) + cur).take(200)
        if (item.device == prefs.deviceId) return
        _latest.value = item
        if (prefs.autoCopy) scope.launch { copyToClipboard(item, toast = false) }
    }

    /** 把一条记录写入本机剪贴板 */
    suspend fun copyToClipboard(item: SyncItem, toast: Boolean = true): Result<Unit> = runCatching {
        if (item.isImage) {
            val file = imageFile(item)
            withContext(Dispatchers.Main) { ClipboardHelper.writeImage(ctx, file, item.mime ?: "image/png") }
            prefs.lastClipFingerprint = ClipboardHelper.fingerprint(
                ClipPayload.Image(file.readBytes(), item.mime ?: "image/png"),
            )
        } else {
            val text = item.text ?: return@runCatching
            withContext(Dispatchers.Main) { ClipboardHelper.writeText(ctx, text) }
            prefs.lastClipFingerprint = ClipboardHelper.fingerprint(ClipPayload.Text(text))
        }
        if (toast) toastMain("已复制")
    }

    /** 下载（或读缓存）图片文件 */
    suspend fun imageFile(item: SyncItem): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "images").apply { mkdirs() }
        val ext = when (item.mime) {
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "png"
        }
        val f = File(dir, "${prefs.pairCode}_${item.id}.$ext")
        if (!f.exists() || f.length() == 0L) {
            val bytes = api().image(item.id)
            val tmp = File(dir, f.name + ".part")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
        }
        f
    }

    /** 发送一条内容到其他设备 */
    suspend fun send(payload: ClipPayload): Result<SyncItem> = withContext(Dispatchers.IO) {
        runCatching {
            if (!prefs.isPaired) throw ApiException("还没有设置匹配码")
            val item = when (payload) {
                is ClipPayload.Text -> api().pushText(prefs.deviceId, prefs.deviceName, payload.text)
                is ClipPayload.Image -> api().pushImage(prefs.deviceId, prefs.deviceName, payload.bytes, payload.mime)
            }
            prefs.lastClipFingerprint = ClipboardHelper.fingerprint(payload)
            onItem(item)
            item
        }
    }

    /**
     * 读取并发送当前剪贴板。onlyIfNew=true 时内容和上次相同就跳过。
     * 必须在窗口获得焦点后调用。
     */
    suspend fun sendClipboard(context: Context, onlyIfNew: Boolean): String? {
        val payload = withContext(Dispatchers.Main) {
            runCatching { ClipboardHelper.read(context) }.getOrNull()
        } ?: return if (onlyIfNew) null else "剪贴板是空的"
        if (onlyIfNew && ClipboardHelper.fingerprint(payload) == prefs.lastClipFingerprint) return null
        return send(payload).fold(
            onSuccess = { if (payload is ClipPayload.Image) "图片已发送" else "已发送到其他设备" },
            onFailure = { "发送失败：${it.message}" },
        )
    }

    suspend fun clearRemote(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            api().clear()
            _items.value = emptyList()
        }
    }

    fun toastMain(msg: String) {
        main.post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }
}

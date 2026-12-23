package com.clipboardx.sync

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
 * 同步核心：维护 WebSocket 连接、最近的中转条目、图片缓存，以及收发剪贴板。
 * 收到的内容写入本地历史（和桌面端一样，来源记为对方设备名）。
 * 界面和后台服务各自“持有”连接，两者都释放后才断开。
 */
@SuppressLint("StaticFieldLeak")
object SyncRepository {
    private const val TAG = "SyncRepo"
    private const val HEARTBEAT_MS = 30_000L
    private const val MIN_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 300_000L
    private lateinit var ctx: Context
    lateinit var prefs: Prefs
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
    private val ingestLock = Mutex()

    // Network awareness (battery): no reconnect attempts while offline, and a network change
    // cuts the backoff wait short instead of retrying blindly on a timer.
    private val online = MutableStateFlow(true)

    // Clips whose send failed (offline, relay error): resent when the network comes back or
    // the socket reconnects. In memory only, newest kept, so nothing piles up on disk.
    private val retryQueue = ArrayDeque<ClipPayload>()
    private val retryLock = Mutex()
    private const val MAX_RETRY = 20
    private val netEpoch = MutableStateFlow(0)
    private var netRegistered = false

    fun init(context: Context) {
        ctx = context.applicationContext
        prefs = App.prefs
        registerNetworkCallback()
    }

    @Synchronized
    private fun registerNetworkCallback() {
        if (netRegistered) return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            online.value = cm.activeNetwork != null
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    online.value = true
                    netEpoch.update { it + 1 }
                    scope.launch { flushRetry() }
                }

                override fun onLost(network: Network) {
                    online.value = cm.activeNetwork != null
                }
            })
            netRegistered = true
        }.onFailure { Log.w(TAG, "network callback unavailable", it); online.value = true }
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
        var backoff = MIN_BACKOFF_MS
        while (gen == generation) {
            if (!online.value) {
                _status.value = SyncStatus.Disconnected
                online.first { it }
                if (gen != generation) return
            }
            _status.value = SyncStatus.Connecting
            val closed = CompletableDeferred<String?>()
            var opened = false
            val ws = api().openSocket(prefs.deviceId, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (gen != generation) return
                    opened = true
                    _status.value = SyncStatus.Connected
                    scope.launch { refresh(catchUp = true) }
                    scope.launch { flushRetry() }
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
            // 应用层心跳：服务器对 "ping" 自动回 "pong"，不会唤醒 Durable Object。
            // 只在连接期间运行；息屏后服务会释放连接（见 SyncService），心跳随之停止。
            val pinger = scope.launch {
                while (true) {
                    delay(HEARTBEAT_MS)
                    if (!ws.send("ping")) break
                }
            }
            val err = closed.await()
            pinger.cancel()
            if (gen != generation) return
            _status.value = if (err != null) SyncStatus.Error(err) else SyncStatus.Disconnected
            if (opened) backoff = MIN_BACKOFF_MS
            val epoch = netEpoch.value
            // Wait out the backoff, but retry at once when the network changes.
            withTimeoutOrNull(backoff) { netEpoch.first { it != epoch } }
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun seenKey() = "sync_seen_${prefs.pairCode}"

    /** 拉取服务器上的最近记录；catchUp 时把离线期间别的设备发来的内容补进历史 */
    suspend fun refresh(catchUp: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val list = api().list(0, 100).sortedByDescending { it.id }
            Log.i(TAG, "refresh: ${list.size} items on relay (catchUp=$catchUp)")
            // Merge, never replace: items pushed over the WebSocket while this request was in
            // flight must not be dropped by an older snapshot.
            _items.update { cur -> (cur + list).distinctBy { it.id }.sortedByDescending { it.id }.take(200) }
            if (catchUp) {
                val sp = ctx.getSharedPreferences("clipboardx", Context.MODE_PRIVATE)
                val maxId = list.maxOfOrNull { it.id } ?: 0L
                val seen = sp.getLong(seenKey(), -1L)
                if (seen < 0) {
                    // First connection with this code: don't flood history with old items.
                    sp.edit().putLong(seenKey(), maxId).apply()
                } else {
                    list.filter { it.id > seen && it.device != prefs.deviceId }
                        .sortedBy { it.id }
                        .forEach { ingestRemote(it) }
                    if (maxId > seen) sp.edit().putLong(seenKey(), maxId).apply()
                }
            }
        }
    }

    private fun markSeen(id: Long) {
        val sp = ctx.getSharedPreferences("clipboardx", Context.MODE_PRIVATE)
        if (id > sp.getLong(seenKey(), -1L)) sp.edit().putLong(seenKey(), id).apply()
    }

    private fun onItem(item: SyncItem) {
        var added = false
        _items.update { cur ->
            if (cur.any { it.id == item.id }) {
                added = false
                cur
            } else {
                added = true
                (listOf(item) + cur).sortedByDescending { it.id }.take(200)
            }
        }
        Log.i(TAG, "item #${item.id} ${item.kind} from ${item.device} (new=$added)")
        if (!added || item.device == prefs.deviceId) return
        _latest.value = item
        scope.launch {
            ingestRemote(item)
            markSeen(item.id)
            if (prefs.autoCopy) copyToClipboard(item, toast = false)
        }
    }

    /** 把其他设备的条目写入本地历史（来源 = 对方设备名） */
    private suspend fun ingestRemote(item: SyncItem) = ingestLock.withLock {
        runCatching {
            val source = item.deviceName.ifBlank { I18n.t("common.other_device") }
            val payload = if (item.isImage) {
                val f = imageFile(item)
                ClipPayload.Image(f.readBytes(), item.mime ?: "image/png")
            } else {
                ClipPayload.Text(item.text ?: return@runCatching)
            }
            val ts = item.createdAt.let { if (it in 1_000_000_000_000L..System.currentTimeMillis()) it else System.currentTimeMillis() }
            // The marker survives in history so ClipboardX 输入法 can tell remote items from local ones.
            App.history.ingest(payload, source, prefs.retention, now = ts, local = false,
                sourceAppId = com.clipboardx.core.ImeBridgeContract.REMOTE_SOURCE_PREFIX + item.device)
            if (payload is ClipPayload.Text) com.clipboardx.sync.ime.ImeBridge.onRemoteIngested(ctx, ClipboardHelper.fingerprint(payload))
        }.onFailure { Log.w(TAG, "ingest of remote item #${item.id} failed", it) }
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
        if (toast) toastMain(I18n.t("preview.copied"))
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

    /** 发送一条内容到其他设备；recordInHistory 时同时记入本地历史 */
    suspend fun send(payload: ClipPayload, recordInHistory: Boolean = true): Result<SyncItem> = withContext(Dispatchers.IO) {
        runCatching {
            if (!prefs.isPaired) throw ApiException(I18n.t("toast.need_pair"))
            val item = when (payload) {
                is ClipPayload.Text -> api().pushText(prefs.deviceId, prefs.deviceName, payload.text)
                is ClipPayload.Rich -> api().pushText(prefs.deviceId, prefs.deviceName, payload.text)
                is ClipPayload.Image -> api().pushImage(prefs.deviceId, prefs.deviceName, payload.bytes, payload.mime)
                is ClipPayload.Files -> api().pushText(prefs.deviceId, prefs.deviceName, payload.names.joinToString("\n"))
            }
            prefs.lastClipFingerprint = ClipboardHelper.fingerprint(payload)
            if (recordInHistory) runCatching { App.history.ingest(payload, null, prefs.retention) }
            onItem(item)
            markSeen(item.id)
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
        } ?: return if (onlyIfNew) null else I18n.t("toast.nothing")
        if (onlyIfNew && ClipboardHelper.fingerprint(payload) == prefs.lastClipFingerprint) return null
        return send(payload).fold(
            onSuccess = { I18n.t(if (payload is ClipPayload.Image) "toast.image_sent" else "toast.sent") },
            onFailure = { I18n.t("toast.send_failed", "msg" to it.message) },
        )
    }

    /** Queues a clip whose send failed; it goes out on the next network/socket recovery. */
    fun enqueueRetry(payload: ClipPayload) {
        scope.launch {
            retryLock.withLock {
                val fp = ClipboardHelper.fingerprint(payload)
                retryQueue.removeAll { ClipboardHelper.fingerprint(it) == fp }
                retryQueue.addLast(payload)
                while (retryQueue.size > MAX_RETRY) retryQueue.removeFirst()
            }
        }
    }

    suspend fun flushRetry() {
        if (!::prefs.isInitialized || !prefs.isPaired) return
        retryLock.withLock {
            var sent = 0
            while (retryQueue.isNotEmpty()) {
                val p = retryQueue.first()
                val r = send(p, recordInHistory = false)
                if (r.isFailure) {
                    CaptureLog.add(ctx, "retry: still failing (${r.exceptionOrNull()?.message}), ${retryQueue.size} queued")
                    return
                }
                retryQueue.removeFirst()
                sent++
            }
            if (sent > 0) CaptureLog.add(ctx, "retry: sent $sent queued clip(s)")
        }
    }

    suspend fun clearRemote(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            api().clear()
            _items.value = emptyList()
        }
    }

    fun toastMain(msg: String) = App.toast(msg)
}

package com.clipboardx.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 和中转服务器对接的同步条目 */
data class SyncItem(
    val id: Long,
    val kind: String,
    val text: String?,
    val mime: String?,
    val size: Long,
    val device: String,
    val deviceName: String,
    val createdAt: Long,
) {
    val isImage get() = kind == "image"

    companion object {
        fun fromJson(o: JSONObject) = SyncItem(
            id = o.getLong("id"),
            kind = o.getString("kind"),
            text = if (o.isNull("text")) null else o.getString("text"),
            mime = if (o.isNull("mime")) null else o.getString("mime"),
            size = o.optLong("size"),
            device = o.optString("device"),
            deviceName = o.optString("device_name"),
            createdAt = o.optLong("created_at"),
        )
    }
}

class ApiException(message: String) : IOException(message)

/** 中转 API 的阻塞式封装，调用方负责放到 IO 线程 */
class Api(private val baseUrl: String, private val code: String) {

    private fun room(path: String) = "${normalizeBase(baseUrl)}/api/rooms/$code/$path"

    fun list(since: Long, limit: Int = 100): List<SyncItem> {
        val req = Request.Builder().url(room("items?since=$since&limit=$limit")).build()
        client.newCall(req).execute().use { resp ->
            val body = checked(resp)
            val arr = JSONObject(body).getJSONArray("items")
            return (0 until arr.length()).map { SyncItem.fromJson(arr.getJSONObject(it)) }
        }
    }

    fun pushText(deviceId: String, deviceName: String, text: String): SyncItem {
        val json = JSONObject()
            .put("device", deviceId)
            .put("device_name", deviceName)
            .put("text", text)
        val req = Request.Builder()
            .url(room("items"))
            .post(json.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            return SyncItem.fromJson(JSONObject(checked(resp)).getJSONObject("item"))
        }
    }

    fun pushImage(deviceId: String, deviceName: String, bytes: ByteArray, mime: String): SyncItem {
        val req = Request.Builder()
            .url(room("items"))
            .header("X-Device", enc(deviceId))
            .header("X-Device-Name", enc(deviceName))
            .post(bytes.toRequestBody(mime.toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            return SyncItem.fromJson(JSONObject(checked(resp)).getJSONObject("item"))
        }
    }

    fun image(id: Long): ByteArray {
        val req = Request.Builder().url(room("items/$id/image")).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException("HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw ApiException("空响应")
        }
    }

    fun clear() {
        val req = Request.Builder().url(room("items")).delete().build()
        client.newCall(req).execute().use { checked(it) }
    }

    fun openSocket(deviceId: String, listener: WebSocketListener): WebSocket {
        val url = room("ws?device=${enc(deviceId)}")
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        return wsClient.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        // OkHttp 自带 ping；DO 侧设置了 ping/pong 自动应答，空闲不计费
        private val wsClient: OkHttpClient = client.newBuilder()
            .readTimeout(0, TimeUnit.SECONDS)
            .build()

        fun normalizeBase(raw: String): String {
            val t = raw.trim().trimEnd('/')
            return if (t.contains("://")) t else "https://$t"
        }

        fun requestPairCode(baseUrl: String): String {
            val req = Request.Builder()
                .url("${normalizeBase(baseUrl)}/api/pair")
                .post(ByteArray(0).toRequestBody(null))
                .build()
            client.newCall(req).execute().use { resp ->
                return JSONObject(checked(resp)).getString("code")
            }
        }

        private fun checked(resp: Response): String {
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull()
                throw ApiException("服务器返回 ${resp.code}${if (msg.isNullOrBlank()) "" else "：$msg"}")
            }
            return body
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}

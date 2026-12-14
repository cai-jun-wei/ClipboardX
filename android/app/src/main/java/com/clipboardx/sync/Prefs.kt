package com.clipboardx.sync

import android.content.Context
import android.os.Build
import java.util.UUID

/** 本地设置。匹配码就是唯一凭据，不需要登录。 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("clipboardx", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("server_url", "") ?: ""
        set(v) = sp.edit().putString("server_url", v.trim().trimEnd('/')).apply()

    var pairCode: String
        get() = sp.getString("pair_code", "") ?: ""
        set(v) = sp.edit().putString("pair_code", normalizeCode(v)).apply()

    var deviceName: String
        get() = sp.getString("device_name", null) ?: defaultDeviceName()
        set(v) = sp.edit().putString("device_name", v.trim()).apply()

    val deviceId: String
        get() {
            sp.getString("device_id", null)?.let { return it }
            val id = UUID.randomUUID().toString().replace("-", "").take(16)
            sp.edit().putString("device_id", id).apply()
            return id
        }

    /** 收到其他设备的内容后自动写入剪贴板 */
    var autoCopy: Boolean
        get() = sp.getBoolean("auto_copy", true)
        set(v) = sp.edit().putBoolean("auto_copy", v).apply()

    /** 打开 App 时，剪贴板里有新内容就自动发送 */
    var autoSendOnOpen: Boolean
        get() = sp.getBoolean("auto_send_on_open", true)
        set(v) = sp.edit().putBoolean("auto_send_on_open", v).apply()

    /** 后台常驻通知，保持实时接收 */
    var backgroundSync: Boolean
        get() = sp.getBoolean("background_sync", true)
        set(v) = sp.edit().putBoolean("background_sync", v).apply()

    /** 上次发送或收到的剪贴板指纹，避免重复发送 */
    var lastClipFingerprint: String
        get() = sp.getString("last_fp", "") ?: ""
        set(v) = sp.edit().putString("last_fp", v).apply()

    val isPaired: Boolean
        get() = serverUrl.isNotBlank() && isValidCode(pairCode)

    fun unpair() {
        sp.edit().remove("pair_code").apply()
    }

    companion object {
        fun normalizeCode(raw: String): String =
            raw.uppercase().filter { !it.isWhitespace() && it != '-' }

        fun isValidCode(code: String): Boolean =
            code.length in 6..16 && code.all { it in 'A'..'Z' || it in '2'..'9' }

        private fun defaultDeviceName(): String {
            val model = Build.MODEL ?: "Android"
            val maker = Build.MANUFACTURER ?: ""
            return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
        }
    }
}

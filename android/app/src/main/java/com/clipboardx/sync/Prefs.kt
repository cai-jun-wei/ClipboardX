package com.clipboardx.sync

import android.content.Context
import android.os.Build
import com.clipboardx.core.RetentionPolicy
import com.clipboardx.core.VaultUnlockPolicy
import com.clipboardx.sync.ui.ThemeId
import com.clipboardx.sync.ui.ThemeMode
import com.clipboardx.sync.ui.UiFontScale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** 本地设置（对应桌面端 AppConfig）。匹配码就是同步的唯一凭据，不需要登录。 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("clipboardx", Context.MODE_PRIVATE)

    /** Bumped on every write so Compose screens can re-read settings. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private fun edit(block: android.content.SharedPreferences.Editor.() -> Unit) {
        sp.edit().apply(block).apply()
        _version.value++
    }

    // ---------------- Sync (unchanged keys from v0.3) ----------------

    var serverUrl: String
        get() = sp.getString("server_url", "") ?: ""
        set(v) = edit { putString("server_url", v.trim().trimEnd('/')) }

    var pairCode: String
        get() = sp.getString("pair_code", "") ?: ""
        set(v) = edit { putString("pair_code", normalizeCode(v)) }

    var deviceName: String
        get() = sp.getString("device_name", null) ?: defaultDeviceName()
        set(v) = edit { putString("device_name", v.trim()) }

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
        set(v) = edit { putBoolean("auto_copy", v) }

    /** 打开 App 时，剪贴板里有新内容就自动发送 */
    var autoSendOnOpen: Boolean
        get() = sp.getBoolean("auto_send_on_open", true)
        set(v) = edit { putBoolean("auto_send_on_open", v) }

    /** 后台常驻通知，保持实时接收 */
    var backgroundSync: Boolean
        get() = sp.getBoolean("background_sync", true)
        set(v) = edit { putBoolean("background_sync", v) }

    /** 复制的图片也同步 */
    var sendImages: Boolean
        get() = sp.getBoolean("send_images", true)
        set(v) = edit { putBoolean("send_images", v) }

    /** 新截屏自动发送到其他设备（需要相册读取权限，默认关闭） */
    var autoSyncScreenshots: Boolean
        get() = sp.getBoolean("auto_sync_screenshots", false)
        set(v) = edit { putBoolean("auto_sync_screenshots", v) }

    /** 上次发送或收到的剪贴板指纹，避免重复发送 */
    var lastClipFingerprint: String
        get() = sp.getString("last_fp", "") ?: ""
        set(v) = sp.edit().putString("last_fp", v).apply()

    val isPaired: Boolean
        get() = serverUrl.isNotBlank() && isValidCode(pairCode)

    fun unpair() = edit { remove("pair_code") }

    // ---------------- General ----------------

    /** "system" | "zh-CN" | "en-US" */
    var locale: String
        get() = sp.getString("locale", "system") ?: "system"
        set(v) = edit { putString("locale", v) }

    /** 打开 App / 悬浮面板时把当前剪贴板记入历史 */
    var captureOnOpen: Boolean
        get() = sp.getBoolean("capture_on_open", true)
        set(v) = edit { putBoolean("capture_on_open", v) }

    /** 单击条目：true = 复制并关闭面板；false = 打开详情 */
    var tapToCopy: Boolean
        get() = sp.getBoolean("tap_to_copy", true)
        set(v) = edit { putBoolean("tap_to_copy", v) }

    /** 悬浮球（SYSTEM_ALERT_WINDOW，默认关闭） */
    var bubbleEnabled: Boolean
        get() = sp.getBoolean("bubble_enabled", false)
        set(v) = edit { putBoolean("bubble_enabled", v) }

    var bubbleX: Int
        get() = sp.getInt("bubble_x", -1)
        set(v) = sp.edit().putInt("bubble_x", v).apply()

    var bubbleY: Int
        get() = sp.getInt("bubble_y", 400)
        set(v) = sp.edit().putInt("bubble_y", v).apply()

    /**
     * Set when the background-capture accessibility service connects, cleared when the user
     * turns it off. Still set while the service is no longer enabled means the system dropped it
     * (MagicOS / EMUI do this after killing the app), so Settings shows a hint.
     */
    var a11yCaptureExpected: Boolean
        get() = sp.getBoolean("a11y_capture_expected", false)
        set(v) = edit { putBoolean("a11y_capture_expected", v) }

    // ---------------- Appearance ----------------

    var themeMode: ThemeMode
        get() = ThemeMode.parse(sp.getString("theme_mode", null))
        set(v) = edit { putString("theme_mode", v.key) }

    var darkTheme: ThemeId
        get() = ThemeId.parse(sp.getString("dark_theme", null), ThemeId.ZedOneDark)
        set(v) = edit { putString("dark_theme", v.key) }

    var lightTheme: ThemeId
        get() = ThemeId.parse(sp.getString("light_theme", null), ThemeId.MinimalLight)
        set(v) = edit { putString("light_theme", v.key) }

    var fontScale: UiFontScale
        get() = UiFontScale.parse(sp.getString("font_scale", null))
        set(v) = edit { putString("font_scale", v.key) }

    // ---------------- Vault & privacy ----------------

    var vaultUnlockPolicy: VaultUnlockPolicy
        get() = VaultUnlockPolicy.parse(sp.getString("vault_unlock_policy", null))
        set(v) = edit { putString("vault_unlock_policy", v.key) }

    var vaultTimeoutMinutes: Int
        get() = sp.getInt("vault_timeout_minutes", 10)
        set(v) = edit { putInt("vault_timeout_minutes", v.coerceIn(1, 1440)) }

    /** 跳过标记为敏感（IS_SENSITIVE）的剪贴板内容，对应桌面 ignore_confidential_clipboard */
    var ignoreConfidential: Boolean
        get() = sp.getBoolean("ignore_confidential", true)
        set(v) = edit { putBoolean("ignore_confidential", v) }

    /** 复制保险箱密码后 45 秒清空剪贴板，对应桌面 restore_clipboard_after_autofill */
    var clearCopiedSecrets: Boolean
        get() = sp.getBoolean("clear_copied_secrets", true)
        set(v) = edit { putBoolean("clear_copied_secrets", v) }

    /** 忽略来自这些应用（包名）的内容：分享，以及无障碍后台捕获（能知道复制发生在哪个应用） */
    var appBlacklist: List<String>
        get() = (sp.getString("app_blacklist", null) ?: DEFAULT_BLACKLIST.joinToString("\n"))
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = edit { putString("app_blacklist", v.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")) }

    // ---------------- Storage ----------------

    var retention: RetentionPolicy
        get() = RetentionPolicy(
            maxDays = sp.getInt("retention_days", 30),
            maxItems = sp.getInt("retention_items", 2000),
            maxItemBytes = sp.getLong("retention_item_bytes", 20L * 1024 * 1024),
        )
        set(v) = edit {
            putInt("retention_days", v.maxDays)
            putInt("retention_items", v.maxItems)
            putLong("retention_item_bytes", v.maxItemBytes)
        }

    // ---------------- Updates ----------------

    var ignoredUpdateVersion: String
        get() = sp.getString("ignored_update_version", "") ?: ""
        set(v) = edit { putString("ignored_update_version", v) }

    companion object {
        val DEFAULT_BLACKLIST = listOf(
            "com.x8bit.bitwarden",
            "com.agilebits.onepassword",
            "keepass2android.keepass2android",
            "com.kunzisoft.keepass.free",
            "io.enpass.app",
        )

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

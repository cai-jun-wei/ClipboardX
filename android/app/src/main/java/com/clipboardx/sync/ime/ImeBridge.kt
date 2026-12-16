package com.clipboardx.sync.ime

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import com.clipboardx.core.ImeBridgeContract
import com.clipboardx.core.RecentRemote
import com.clipboardx.core.imeBridgeConnected
import com.clipboardx.sync.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the 设置 screen shows about ClipboardX 输入法. */
enum class ImeBridgeStatus { CONNECTED, INSTALLED_NOT_DEFAULT, INSTALLED_NOT_SEEN, NOT_INSTALLED }

/**
 * App side of the bridge to ClipboardX 输入法 (see [ImeBridgeProvider]): remembers which texts just
 * arrived from other devices (so the keyboard cannot echo them back), when the keyboard last said
 * hello, and tells the keyboard when history changed.
 */
object ImeBridge {
    val authority: String get() = BuildConfig.APPLICATION_ID + ".imebridge"
    val recentUri: Uri get() = Uri.parse("content://$authority/${ImeBridgeContract.PATH_RECENT}")

    private const val KEY_LAST_SEEN = "ime_bridge_last_seen"
    private const val KEY_CLIENT_VERSION = "ime_bridge_client_version"

    val recentRemote = RecentRemote()

    private val _lastSeen = MutableStateFlow(0L)
    val lastSeen: StateFlow<Long> = _lastSeen

    fun init(context: Context) {
        _lastSeen.value = context.getSharedPreferences("clipboardx", Context.MODE_PRIVATE).getLong(KEY_LAST_SEEN, 0L)
    }

    fun noteHello(context: Context, clientVersion: String?) {
        val now = System.currentTimeMillis()
        _lastSeen.value = now
        context.getSharedPreferences("clipboardx", Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_SEEN, now).putString(KEY_CLIENT_VERSION, clientVersion).apply()
    }

    fun clientVersion(context: Context): String? =
        context.getSharedPreferences("clipboardx", Context.MODE_PRIVATE).getString(KEY_CLIENT_VERSION, null)

    /** A text item from another device was written to history: remember it and wake the keyboard. */
    fun onRemoteIngested(context: Context, fingerprint: String) {
        recentRemote.note(fingerprint, System.currentTimeMillis())
        notifyChanged(context)
    }

    fun notifyChanged(context: Context) {
        runCatching { context.contentResolver.notifyChange(recentUri, null) }
    }

    fun isImeInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(ImeBridgeContract.IME_PACKAGE, 0); true
    }.getOrDefault(false)

    fun defaultImeSetting(context: Context): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) }.getOrNull()

    fun status(context: Context, now: Long = System.currentTimeMillis()): ImeBridgeStatus {
        if (!isImeInstalled(context)) return ImeBridgeStatus.NOT_INSTALLED
        if (!ImeBridgeContract.isDefaultIme(defaultImeSetting(context), ImeBridgeContract.IME_PACKAGE))
            return ImeBridgeStatus.INSTALLED_NOT_DEFAULT
        return if (imeBridgeConnected(_lastSeen.value, now)) ImeBridgeStatus.CONNECTED else ImeBridgeStatus.INSTALLED_NOT_SEEN
    }

    /** Whether the keyboard holds the bridge permission (i.e. is signed with this app's key). */
    fun imeHasPermission(context: Context): Boolean =
        context.packageManager.checkPermission(ImeBridgeContract.PERMISSION, ImeBridgeContract.IME_PACKAGE) ==
            PackageManager.PERMISSION_GRANTED
}

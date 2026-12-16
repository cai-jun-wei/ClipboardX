package com.clipboardx.sync.ime

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.clipboardx.core.ImeBridgeContract
import com.clipboardx.core.ImePushDecision
import com.clipboardx.core.decideImePush
import com.clipboardx.sync.App
import com.clipboardx.sync.BuildConfig
import com.clipboardx.sync.ClipPayload
import com.clipboardx.sync.ClipboardHelper
import com.clipboardx.sync.SyncRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The bridge ClipboardX 输入法 talks to. Protected twice:
 *  1. `android:permission` is [ImeBridgeContract.PERMISSION], a signature permission: only an APK
 *     signed with this app's key holds it (the system enforces this before any method runs).
 *  2. Every call must come from the user's current default input method.
 *
 * The keyboard hands over local copies (`push_local`), which go through the same history and send
 * path as any other capture, and reads recent text history (`query recent`). Clipboard text is never logged.
 */
class ImeBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun callerIsDefaultIme(): Boolean {
        val ctx = context ?: return false
        return ImeBridgeContract.isDefaultIme(ImeBridge.defaultImeSetting(ctx), callingPackage)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return result(ImeBridgeContract.RESULT_ERROR)
        App.init(ctx)
        if (!callerIsDefaultIme()) return result(ImeBridgeContract.RESULT_NOT_DEFAULT_IME)
        return when (method) {
            ImeBridgeContract.METHOD_HELLO -> {
                ImeBridge.noteHello(ctx, extras?.getString(ImeBridgeContract.EXTRA_CLIENT_VERSION))
                result(ImeBridgeContract.RESULT_OK).apply {
                    putInt(ImeBridgeContract.EXTRA_PROTOCOL, ImeBridgeContract.PROTOCOL)
                    putBoolean(ImeBridgeContract.EXTRA_PAIRED, App.prefs.isPaired)
                    putString(ImeBridgeContract.EXTRA_DEVICE_NAME, App.prefs.deviceName)
                    putString(ImeBridgeContract.EXTRA_APP_VERSION, BuildConfig.VERSION_NAME)
                }
            }
            ImeBridgeContract.METHOD_PUSH_LOCAL -> result(pushLocal(arg))
            else -> result(ImeBridgeContract.RESULT_ERROR)
        }
    }

    private fun pushLocal(text: String?): String {
        if (!ImeBridgeContract.bridgeable(text)) return ImeBridgeContract.RESULT_SKIPPED
        val ctx = context ?: return ImeBridgeContract.RESULT_ERROR
        val prefs = App.prefs
        val payload = ClipPayload.Text(text!!)
        val fp = ClipboardHelper.fingerprint(payload)
        val decision = decideImePush(fp, prefs.lastClipFingerprint, ImeBridge.recentRemote.receivedAt(fp),
            System.currentTimeMillis(), prefs.isPaired, prefs.autoSendOnOpen)
        if (decision == ImePushDecision.DUPLICATE) return ImeBridgeContract.RESULT_DUPLICATE
        // History first (quick, so the keyboard's tab sees it); the upload runs on the app's scope.
        runCatching {
            runBlocking {
                App.history.ingest(payload, null, prefs.retention, sourceAppId = ImeBridgeContract.IME_SOURCE_ID)
            }
        }.onFailure { Log.w(TAG, "ingest from keyboard failed (${it.javaClass.simpleName})") }.getOrNull()
            ?: return ImeBridgeContract.RESULT_SKIPPED
        prefs.lastClipFingerprint = fp
        ImeBridge.notifyChanged(ctx)
        if (decision == ImePushDecision.SAVE_ONLY) return ImeBridgeContract.RESULT_SAVED
        App.scope.launch {
            SyncRepository.send(payload, recordInHistory = false)
                .onFailure { Log.w(TAG, "upload of keyboard clip failed (${it.javaClass.simpleName})") }
            runCatching { App.history.prune(prefs.retention) }
        }
        return ImeBridgeContract.RESULT_SENT
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor? {
        val ctx = context ?: return null
        App.init(ctx)
        if (uri.pathSegments.firstOrNull() != ImeBridgeContract.PATH_RECENT || !callerIsDefaultIme()) return null
        val limit = ImeBridgeContract.clampLimit(uri.getQueryParameter(ImeBridgeContract.PARAM_LIMIT))
        val cursor = MatrixCursor(ImeBridgeContract.COLUMNS)
        val rows = runCatching { App.db.clips().recentTextNow(limit) }.getOrDefault(emptyList())
        for (e in rows) {
            if (e.byteSize > ImeBridgeContract.MAX_TEXT_BYTES) continue
            val text = App.history.fullText(e)
            if (!ImeBridgeContract.bridgeable(text)) continue
            val remote = ImeBridgeContract.isRemoteSource(e.sourceAppId)
            cursor.addRow(arrayOf<Any?>(e.id, text, e.contentHash, if (remote) e.sourceAppName else null,
                e.updatedAt, if (remote) 1 else 0))
        }
        cursor.setNotificationUri(ctx.contentResolver, ImeBridge.recentUri)
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun result(code: String) = Bundle().apply { putString(ImeBridgeContract.EXTRA_RESULT, code) }

    private companion object { const val TAG = "ImeBridge" }
}

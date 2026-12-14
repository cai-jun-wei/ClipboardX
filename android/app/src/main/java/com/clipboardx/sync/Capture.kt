package com.clipboardx.sync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Single entry point for putting clipboard content into history. Android 10+ only lets the
 * focused app read the clipboard, so callers are the foreground activity, the transparent
 * tile / notification activity, the share target, the bubble panel, and (Android 9 and older)
 * the background service's clip listener.
 */
object Capture {
    sealed class Outcome {
        data class Saved(val id: Long, val sent: String?) : Outcome()
        data object Empty : Outcome()
        data object Sensitive : Outcome()
        data object Blacklisted : Outcome()
        data object Skipped : Outcome()
    }

    /** Reads the clipboard (call after the window has focus) and saves it. */
    suspend fun captureClipboard(context: Context, sourceApp: String?, send: Boolean, onlyIfNew: Boolean = true): Outcome {
        val read = withContext(Dispatchers.Main) { runCatching { ClipboardHelper.readDetailed(context) }.getOrNull() }
            ?: return Outcome.Empty
        if (read.sensitive && App.prefs.ignoreConfidential) return Outcome.Sensitive
        // Our own sensitive writes (vault passwords) never enter history.
        if (read.sensitive && read.label == ClipboardHelper.LABEL) return Outcome.Sensitive
        return save(read.payload, sourceApp, send, onlyIfNew = onlyIfNew)
    }

    /** Saves a payload from any source; optionally sends it to paired devices when new. */
    suspend fun save(payload: ClipPayload, sourceApp: String?, send: Boolean, sourcePackage: String? = null, onlyIfNew: Boolean = true): Outcome {
        if (sourcePackage != null && App.prefs.appBlacklist.any { it.equals(sourcePackage, ignoreCase = true) }) {
            return Outcome.Blacklisted
        }
        val id = withContext(Dispatchers.IO) {
            App.history.ingest(payload, sourceApp, App.prefs.retention)
        } ?: return Outcome.Skipped
        var sent: String? = null
        val prefs = App.prefs
        val fp = ClipboardHelper.fingerprint(payload)
        val sendable = payload is ClipPayload.Text || payload is ClipPayload.Rich ||
            (payload is ClipPayload.Image && prefs.sendImages)
        if (send && prefs.isPaired && sendable && (!onlyIfNew || fp != prefs.lastClipFingerprint)) {
            val wire = if (payload is ClipPayload.Rich) ClipPayload.Text(payload.text) else payload
            sent = SyncRepository.send(wire, recordInHistory = false).fold(
                onSuccess = { I18n.t(if (payload is ClipPayload.Image) "toast.image_sent" else "toast.sent") },
                onFailure = { I18n.t("toast.send_failed", "msg" to it.message) },
            )
        }
        prefs.lastClipFingerprint = fp
        withContext(Dispatchers.IO) { runCatching { App.history.prune(prefs.retention) } }
        return Outcome.Saved(id, sent)
    }

    fun describe(o: Outcome): String = when (o) {
        is Outcome.Saved -> o.sent ?: I18n.t("toast.saved")
        Outcome.Empty -> I18n.t("toast.nothing")
        Outcome.Sensitive -> I18n.t("toast.ignored_sensitive")
        Outcome.Blacklisted -> I18n.t("toast.ignored_app")
        Outcome.Skipped -> I18n.t("toast.nothing")
    }
}

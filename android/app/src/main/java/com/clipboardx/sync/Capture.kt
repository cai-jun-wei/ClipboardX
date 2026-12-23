package com.clipboardx.sync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Single entry point for putting clipboard content into history. Android 10+ only lets the
 * focused app read the clipboard, so callers are the foreground activity, the transparent
 * tile / notification activity, the share target, the bubble panel, the accessibility-based
 * background capture ([BackgroundCapture]) and (Android 9 and older) the background service's
 * clip listener.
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
        return saveRead(read, sourceApp, send, onlyIfNew = onlyIfNew)
    }

    /** Applies the privacy filters to a clipboard read, then saves it like [save]. */
    suspend fun saveRead(read: ClipRead, sourceApp: String?, send: Boolean, sourcePackage: String? = null, onlyIfNew: Boolean = true): Outcome {
        if (isSensitive(read)) return Outcome.Sensitive
        return save(read.payload, sourceApp, send, sourcePackage = sourcePackage, onlyIfNew = onlyIfNew)
    }

    /** IS_SENSITIVE clips are skipped when the user asked; our own sensitive writes (vault passwords) always are. */
    fun isSensitive(read: ClipRead): Boolean =
        (read.sensitive && App.prefs.ignoreConfidential) || (read.sensitive && read.label == ClipboardHelper.LABEL)

    /** Saves a payload from any source; optionally sends it to paired devices when new. */
    suspend fun save(payload: ClipPayload, sourceApp: String?, send: Boolean, sourcePackage: String? = null, onlyIfNew: Boolean = true): Outcome {
        if (sourcePackage != null && App.prefs.appBlacklist.any { it.equals(sourcePackage, ignoreCase = true) }) {
            return Outcome.Blacklisted
        }
        val id = withContext(Dispatchers.IO) {
            App.history.ingest(payload, sourceApp, App.prefs.retention, sourceAppId = sourcePackage)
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
                onFailure = {
                    SyncRepository.enqueueRetry(wire)
                    I18n.t("toast.send_failed_queued", "msg" to it.message)
                },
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

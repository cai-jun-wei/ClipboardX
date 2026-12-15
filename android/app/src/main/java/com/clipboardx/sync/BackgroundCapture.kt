package com.clipboardx.sync

import android.content.Context
import com.clipboardx.core.CaptureDedup
import java.util.concurrent.ConcurrentHashMap

/**
 * Where clipboard reads made by the accessibility service (direct read, focus overlay, or the
 * transparent [ClipReadActivity]) end up. Dedups against the last background capture and the
 * app's own writes (synced clips, copies from history), then hands the read to the same
 * [Capture.saveRead] path the foreground capture uses, so privacy filters, history, retention
 * and sending to paired devices behave identically.
 *
 * Clipboard content and event text are never logged.
 */
object BackgroundCapture {
    private val dedup = CaptureDedup()
    private val labels = ConcurrentHashMap<String, String>()

    /** Saves [read] (if any) as coming from [sourcePackage]. Returns what happened. */
    suspend fun deliver(context: Context, read: ClipRead?, sourcePackage: String?): Capture.Outcome {
        if (read == null) return Capture.Outcome.Empty
        val prefs = App.prefs
        val fp = ClipboardHelper.fingerprint(read.payload)
        val own = prefs.lastClipFingerprint
        val isNew = synchronized(dedup) {
            // The app wrote something itself since our last capture: that write is now "the
            // last thing on the clipboard", so copying the previous capture again counts as new.
            if (own.isNotEmpty() && own != dedup.last) dedup.record(own)
            val n = dedup.isNew(fp, own)
            if (n) dedup.record(fp)
            n
        }
        if (!isNew) return Capture.Outcome.Skipped
        val send = prefs.isPaired && prefs.autoSendOnOpen
        return Capture.saveRead(read, appLabel(context, sourcePackage), send, sourcePackage = sourcePackage, onlyIfNew = true)
    }

    /** The app's display name for history's "source" column; falls back to the package name. */
    fun appLabel(context: Context, pkg: String?): String? {
        if (pkg.isNullOrBlank()) return null
        return labels.getOrPut(pkg) {
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
        }
    }
}

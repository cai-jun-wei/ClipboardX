package com.clipboardx.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small persisted log of background (accessibility) capture attempts, so a user can see where a
 * copy that never reached the computer got lost: no read, filtered, saved but not sent, send
 * failed, sent later from the retry queue. Never stores clipboard content, only steps and errors.
 */
object CaptureLog {
    private const val KEY = "capture_log_v1"
    private const val MAX = 40
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private var loaded = false

    private fun sp(ctx: Context) = ctx.getSharedPreferences("clipboardx_capture_log", Context.MODE_PRIVATE)

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        _lines.value = sp(ctx).getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() }
    }

    @Synchronized
    fun add(ctx: Context, msg: String) {
        load(ctx)
        val line = fmt.format(Date()) + "  " + msg.replace('\n', ' ').take(160)
        val next = (listOf(line) + _lines.value).take(MAX)
        _lines.value = next
        sp(ctx).edit().putString(KEY, next.joinToString("\n")).apply()
    }

    @Synchronized
    fun clear(ctx: Context) {
        _lines.value = emptyList()
        sp(ctx).edit().remove(KEY).apply()
    }

    /** Background captures are silent on success; a failed send gets a toast. */
    fun toastIfFailed(o: Capture.Outcome) {
        val sent = (o as? Capture.Outcome.Saved)?.sent ?: return
        if (sent != I18n.t("toast.sent") && sent != I18n.t("toast.image_sent")) App.toast(sent)
    }

    fun describe(o: Capture.Outcome): String = when (o) {
        is Capture.Outcome.Saved -> "saved" + (o.sent?.let { ", $it" } ?: ", not sent (auto-send off or not paired)")
        Capture.Outcome.Empty -> "clipboard empty"
        Capture.Outcome.Sensitive -> "ignored: sensitive"
        Capture.Outcome.Blacklisted -> "ignored: app blacklisted"
        Capture.Outcome.Skipped -> "skipped: same as last"
    }
}

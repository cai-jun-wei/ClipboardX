package com.clipboardx.core

/**
 * Pure logic behind the Android accessibility-based background capture: deciding whether an
 * accessibility event looks like "the user just copied something", rate-limiting the clipboard
 * reads that follow, resolving which app the copy came from, and de-duplicating captures.
 *
 * Nothing here touches Android APIs, so it is unit-tested on the plain JVM. Event text handed
 * in is only compared against fixed label lists in memory; it is never stored or logged.
 */
object CopyEventMatcher {
    /** The accessibility event kinds the service subscribes to, mapped from AccessibilityEvent types. */
    enum class Kind { Click, LongClick, SelectionChanged, Notification, Announcement, WindowState, Other }

    enum class Strength { None, Weak, Strong }

    /**
     * Buttons / menu items that copy to the clipboard. Compared after [normalize], so case,
     * whitespace and trailing punctuation do not matter.
     */
    val COPY_LABELS: Set<String> = setOf(
        "复制", "拷贝", "複製", "复制链接", "複製連結", "复制文本", "复制文字", "复制内容", "复制全部", "全部复制",
        "复制全文", "复制网址", "复制地址", "复制号码", "复制代码", "复制口令", "复制淘口令", "复制到剪贴板",
        "复制链接地址", "复制图片", "复制消息", "拷贝链接", "复制分享链接",
        "copy", "copylink", "copytext", "copyall", "copyurl", "copyaddress", "copycode", "copynumber",
        "copytoclipboard", "copylinkaddress", "copyimage", "copymessage", "copysharelink",
    )

    /** Confirmation text shown after a copy (toasts, snackbars, announcements, SystemUI overlay). */
    val COPIED_MARKERS: List<String> = listOf(
        "已复制", "复制成功", "已拷贝", "拷贝成功", "已複製", "複製成功", "已经复制", "已复制到剪贴板", "已复制到剪切板",
        "copiedtoclipboard", "copied", "copysuccess", "copysucceeded",
    )

    /** Longest confirmation text we still treat as a copy toast (longer text is a real notification). */
    const val MAX_CONFIRM_LEN = 40
    /** Longest button label we treat as a copy action. */
    const val MAX_LABEL_LEN = 16

    /** Lower-case, drop whitespace and punctuation so "Copy link…" and "复制 链接" both match. */
    fun normalize(s: CharSequence): String {
        val sb = StringBuilder(s.length)
        for (ch in s.toString().lowercase()) {
            if (Character.isLetterOrDigit(ch)) sb.append(ch)
        }
        return sb.toString()
    }

    /** True when [label] (a clicked view's text or content description) is a copy button. */
    fun isCopyLabel(label: CharSequence?): Boolean {
        if (label.isNullOrBlank() || label.length > MAX_LABEL_LEN) return false
        val n = normalize(label)
        if (n.isEmpty()) return false
        if (n in COPY_LABELS) return true
        // "复制XX" short actions (复制群号, 复制邮箱…) and "copy xx" (copy email, copy id…).
        if (n.startsWith("复制") && n.length <= 6) return true
        if (n.startsWith("拷贝") && n.length <= 6) return true
        val lower = label.toString().trim().lowercase()
        if (lower.startsWith("copy ") && lower.length <= MAX_LABEL_LEN) return true
        return false
    }

    /** True when [text] reads like a short "copied" confirmation. */
    fun isCopiedConfirmation(text: CharSequence?): Boolean {
        if (text.isNullOrBlank() || text.length > MAX_CONFIRM_LEN) return false
        val n = normalize(text)
        return COPIED_MARKERS.any { n.contains(it) }
    }

    /**
     * Classifies one event. [texts] are the event's text items plus its content description.
     * [className] is the event's class name (Toast notifications carry "android.widget.Toast…").
     * [selectionWasNonEmpty]/[selectionNowEmpty] describe a selection change: a selection that
     * collapses after being non-empty is a weak hint the user tapped "Copy" in a text toolbar.
     * Weak hints are ignored inside editable fields, where focusing an overlay could disturb typing.
     */
    fun classify(
        kind: Kind,
        texts: List<CharSequence?>,
        className: CharSequence? = null,
        isPassword: Boolean = false,
        selectionWasNonEmpty: Boolean = false,
        selectionNowEmpty: Boolean = false,
        editable: Boolean = false,
    ): Strength {
        if (isPassword) return Strength.None
        return when (kind) {
            Kind.Click, Kind.LongClick ->
                if (texts.any { isCopyLabel(it) }) Strength.Strong else Strength.None
            Kind.Notification -> {
                val isToast = className?.contains("Toast") == true
                // A real notification only counts when its whole text is a short confirmation.
                if (texts.any { isCopiedConfirmation(it) } && (isToast || texts.all { (it?.length ?: 0) <= MAX_CONFIRM_LEN })) {
                    Strength.Strong
                } else {
                    Strength.None
                }
            }
            Kind.Announcement, Kind.WindowState ->
                if (texts.any { isCopiedConfirmation(it) }) Strength.Strong else Strength.None
            Kind.SelectionChanged ->
                if (selectionWasNonEmpty && selectionNowEmpty && !editable) Strength.Weak else Strength.None
            Kind.Other -> Strength.None
        }
    }
}

/**
 * Rate-limits clipboard reads. A burst of triggers (a click on "Copy" followed by its toast)
 * collapses into a single read; weak triggers need a longer quiet period than strong ones.
 * Not thread-safe; call it from one thread (the service's main thread).
 */
class CaptureDebouncer(
    val strongDelayMs: Long = 250,
    val weakDelayMs: Long = 700,
    val strongMinIntervalMs: Long = 800,
    val weakMinIntervalMs: Long = 4_000,
) {
    private var lastRunAt = Long.MIN_VALUE / 2
    private var pendingUntil: Long? = null

    /**
     * Returns the delay before a read should run for this trigger, or null when it should be
     * dropped (no trigger, a read is already pending, or one ran too recently).
     */
    fun offer(strength: CopyEventMatcher.Strength, now: Long): Long? {
        val (delay, minInterval) = when (strength) {
            CopyEventMatcher.Strength.None -> return null
            CopyEventMatcher.Strength.Strong -> strongDelayMs to strongMinIntervalMs
            CopyEventMatcher.Strength.Weak -> weakDelayMs to weakMinIntervalMs
        }
        if (pendingUntil != null) return null
        val earliest = lastRunAt + minInterval
        val runAt = maxOf(now + delay, earliest)
        pendingUntil = runAt
        return runAt - now
    }

    /** Call when the scheduled read starts. */
    fun onRun(now: Long) {
        pendingUntil = null
        lastRunAt = now
    }

    /** Call if a scheduled read is cancelled (service torn down). */
    fun reset() {
        pendingUntil = null
    }

    val hasPending: Boolean get() = pendingUntil != null
}

/**
 * Decides whether a clipboard read is new. Remembers the hash of the last background capture
 * and is also handed the app's own "last written / last synced" fingerprint so content the app
 * itself put on the clipboard (a synced clip, a copy from history) is never captured again.
 */
class CaptureDedup(private val window: Int = 8) {
    private val recent = ArrayDeque<String>()

    /** True when [fingerprint] is not an echo of the app's own write and was not just captured. */
    fun isNew(fingerprint: String, ownLastWrite: String?): Boolean {
        if (fingerprint.isEmpty()) return false
        if (ownLastWrite != null && fingerprint == ownLastWrite) return false
        return recent.lastOrNull() != fingerprint
    }

    fun record(fingerprint: String) {
        recent.remove(fingerprint)
        recent.addLast(fingerprint)
        while (recent.size > window) recent.removeFirst()
    }

    val last: String? get() = recent.lastOrNull()
}

/** Works out which app a copy came from, given the event's package and the last foreground app. */
object CopySource {
    /** Packages that show copy UI on behalf of the app underneath (SystemUI clipboard overlay, IMEs…). */
    val SYSTEM_PACKAGES: Set<String> = setOf(
        "android", "com.android.systemui", "com.hihonor.systemui", "com.huawei.systemui",
        "com.android.intentresolver", "com.android.internal",
    )

    fun resolve(eventPackage: String?, lastForeground: String?, ownPackage: String, imePackages: Set<String> = emptySet()): String? {
        val pkg = eventPackage?.takeIf { it.isNotBlank() }
        if (pkg == null || pkg in SYSTEM_PACKAGES || pkg in imePackages) {
            return lastForeground?.takeIf { it != ownPackage && it !in SYSTEM_PACKAGES && it !in imePackages }
        }
        return pkg
    }

    fun isBlacklisted(pkg: String?, blacklist: Collection<String>): Boolean =
        pkg != null && blacklist.any { it.equals(pkg, ignoreCase = true) }
}

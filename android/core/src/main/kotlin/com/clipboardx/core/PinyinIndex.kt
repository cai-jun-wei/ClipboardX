package com.clipboardx.core

import net.sourceforge.pinyin4j.PinyinHelper
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType
import net.sourceforge.pinyin4j.format.HanyuPinyinVCharType

/**
 * Port of `crates/clipboardx-core/src/pinyin_index.rs`: a space-delimited index holding the
 * initials and the full toneless pinyin of every Han character, so `jtb` finds "剪贴板".
 * Only the first 1024 characters are scanned, as on the desktop.
 */
object PinyinIndex {
    private val format = HanyuPinyinOutputFormat().apply {
        caseType = HanyuPinyinCaseType.LOWERCASE
        toneType = HanyuPinyinToneType.WITHOUT_TONE
        vCharType = HanyuPinyinVCharType.WITH_V
    }

    /** Toneless pinyin of one character (most common reading), or null when it is not Han. */
    fun pinyinOf(ch: Char): String? {
        if (ch.code < 0x3007) return null
        return try {
            PinyinHelper.toHanyuPinyinStringArray(ch, format)?.firstOrNull()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun build(text: String): String {
        if (text.isEmpty()) return ""
        val full = StringBuilder()
        val initials = StringBuilder()
        var han = 0
        var seen = 0
        var i = 0
        while (i < text.length && seen < 1024) {
            val c = text[i]
            if (Character.isHighSurrogate(c) && i + 1 < text.length) {
                i += 2
                seen++
                continue
            }
            pinyinOf(c)?.let { py ->
                full.append(py)
                initials.append(py[0])
                han++
            }
            i++
            seen++
        }
        if (han == 0) return ""
        return "$initials $full"
    }
}

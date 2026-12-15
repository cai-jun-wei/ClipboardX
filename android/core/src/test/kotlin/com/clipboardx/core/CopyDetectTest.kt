package com.clipboardx.core

import com.clipboardx.core.CopyEventMatcher.Kind
import com.clipboardx.core.CopyEventMatcher.Strength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyEventMatcherTest {
    @Test
    fun copyButtonLabelsMatch() {
        for (l in listOf("复制", "Copy", "COPY", "拷贝", "复制链接", "Copy link", "copy link…", "复制 链接", "复制群号", "Copy email", "複製", "全部复制", "复制淘口令")) {
            assertTrue(l, CopyEventMatcher.isCopyLabel(l))
        }
    }

    @Test
    fun nonCopyLabelsDoNotMatch() {
        for (l in listOf(null, "", "  ", "粘贴", "Paste", "Copyright", "分享", "Cut", "复制到文件夹并重命名所有文件", "This is a long message that mentions copy somewhere")) {
            assertFalse(l.toString(), CopyEventMatcher.isCopyLabel(l))
        }
    }

    @Test
    fun copiedConfirmationsMatch() {
        for (t in listOf("已复制", "已复制到剪贴板", "复制成功", "Copied", "Copied to clipboard", "Link copied", "已拷贝", "内容已复制")) {
            assertTrue(t, CopyEventMatcher.isCopiedConfirmation(t))
        }
        assertFalse(CopyEventMatcher.isCopiedConfirmation("复制"))
        assertFalse(CopyEventMatcher.isCopiedConfirmation("Download complete"))
        // Long text (a chat message that happens to say 已复制) is not a confirmation toast.
        assertFalse(CopyEventMatcher.isCopiedConfirmation("我刚才已复制了那段文字，但是后来又发现还有很多别的内容需要你帮忙一起检查一下然后再发给我好吗谢谢你"))
    }

    @Test
    fun clicksOnCopyAreStrong() {
        assertEquals(Strength.Strong, CopyEventMatcher.classify(Kind.Click, listOf("复制")))
        assertEquals(Strength.Strong, CopyEventMatcher.classify(Kind.LongClick, listOf(null, "Copy link")))
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.Click, listOf("发送")))
    }

    @Test
    fun toastsAndAnnouncementsAreStrong() {
        assertEquals(Strength.Strong, CopyEventMatcher.classify(Kind.Notification, listOf("已复制"), "android.widget.Toast\$TN"))
        assertEquals(Strength.Strong, CopyEventMatcher.classify(Kind.Announcement, listOf("Copied to clipboard")))
        assertEquals(Strength.Strong, CopyEventMatcher.classify(Kind.WindowState, listOf("链接已复制")))
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.Notification, listOf("新消息", "张三: 在吗"), "android.app.Notification"))
    }

    @Test
    fun selectionCollapseIsWeakOutsideEditors() {
        assertEquals(Strength.Weak, CopyEventMatcher.classify(Kind.SelectionChanged, emptyList(), selectionWasNonEmpty = true, selectionNowEmpty = true))
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.SelectionChanged, emptyList(), selectionWasNonEmpty = true, selectionNowEmpty = true, editable = true))
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.SelectionChanged, emptyList(), selectionWasNonEmpty = false, selectionNowEmpty = true))
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.SelectionChanged, emptyList(), selectionWasNonEmpty = true, selectionNowEmpty = false))
    }

    @Test
    fun passwordFieldsAreIgnored() {
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.Click, listOf("复制"), isPassword = true))
    }

    @Test
    fun otherKindsIgnored() {
        assertEquals(Strength.None, CopyEventMatcher.classify(Kind.Other, listOf("复制")))
    }
}

class CaptureDebouncerTest {
    @Test
    fun strongTriggerSchedulesAfterShortDelay() {
        val d = CaptureDebouncer(strongDelayMs = 250)
        assertEquals(250L, d.offer(Strength.Strong, 1_000))
        assertTrue(d.hasPending)
    }

    @Test
    fun noneIsDropped() {
        assertNull(CaptureDebouncer().offer(Strength.None, 0))
    }

    @Test
    fun burstCollapsesIntoOneRead() {
        val d = CaptureDebouncer()
        assertEquals(250L, d.offer(Strength.Strong, 1_000)) // click on 复制
        assertNull(d.offer(Strength.Strong, 1_100)) // its 已复制 toast
        assertNull(d.offer(Strength.Weak, 1_150))
        d.onRun(1_250)
        assertFalse(d.hasPending)
    }

    @Test
    fun minIntervalPushesNextReadBack() {
        val d = CaptureDebouncer(strongDelayMs = 250, strongMinIntervalMs = 800)
        d.offer(Strength.Strong, 0)
        d.onRun(250)
        // Next strong trigger 100 ms after the read: must wait until 250 + 800.
        assertEquals(800L, d.offer(Strength.Strong, 250))
        d.onRun(1_050)
        // Long after: just the normal delay.
        assertEquals(250L, d.offer(Strength.Strong, 10_000))
    }

    @Test
    fun weakTriggersNeedLongerQuietPeriod() {
        val d = CaptureDebouncer(weakDelayMs = 700, weakMinIntervalMs = 4_000)
        assertEquals(700L, d.offer(Strength.Weak, 0))
        d.onRun(700)
        assertEquals(3_700L, d.offer(Strength.Weak, 1_000))
    }

    @Test
    fun resetClearsPending() {
        val d = CaptureDebouncer()
        d.offer(Strength.Strong, 0)
        d.reset()
        assertFalse(d.hasPending)
        assertTrue(d.offer(Strength.Strong, 10) != null)
    }
}

class CaptureDedupTest {
    @Test
    fun firstCaptureIsNew() {
        assertTrue(CaptureDedup().isNew("aa", null))
    }

    @Test
    fun sameAsLastCaptureIsNotNew() {
        val d = CaptureDedup()
        d.record("aa")
        assertFalse(d.isNew("aa", null))
        assertTrue(d.isNew("bb", null))
    }

    @Test
    fun ownWritesAreNeverCaptured() {
        val d = CaptureDedup()
        // The app just wrote a synced clip with fingerprint "sync1".
        assertFalse(d.isNew("sync1", "sync1"))
        assertTrue(d.isNew("other", "sync1"))
    }

    @Test
    fun copyingAgainAfterSomethingElseIsNew() {
        val d = CaptureDedup()
        d.record("aa")
        d.record("bb")
        assertTrue(d.isNew("aa", null))
        d.record("aa")
        assertEquals("aa", d.last)
    }

    @Test
    fun emptyFingerprintIgnored() {
        assertFalse(CaptureDedup().isNew("", null))
    }
}

class CopySourceTest {
    private val own = "com.clipboardx.sync"

    @Test
    fun eventPackageWins() {
        assertEquals("com.tencent.mm", CopySource.resolve("com.tencent.mm", "com.android.chrome", own))
    }

    @Test
    fun systemUiFallsBackToForegroundApp() {
        assertEquals("com.android.chrome", CopySource.resolve("com.android.systemui", "com.android.chrome", own))
        assertEquals("com.android.chrome", CopySource.resolve("com.baidu.input_huawei", "com.android.chrome", own, setOf("com.baidu.input_huawei")))
        assertNull(CopySource.resolve(null, own, own))
    }

    @Test
    fun blacklistMatchesIgnoringCase() {
        assertTrue(CopySource.isBlacklisted("com.x8bit.Bitwarden", listOf("com.x8bit.bitwarden")))
        assertFalse(CopySource.isBlacklisted("com.tencent.mm", listOf("com.x8bit.bitwarden")))
        assertFalse(CopySource.isBlacklisted(null, listOf("com.x8bit.bitwarden")))
    }
}

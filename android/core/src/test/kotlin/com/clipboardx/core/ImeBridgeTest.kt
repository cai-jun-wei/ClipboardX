package com.clipboardx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeBridgeTest {
    @Test fun echoOfTheLastClipIsADuplicate() {
        assertEquals(ImePushDecision.DUPLICATE, decideImePush("a", "a", null, 0, paired = true, autoSend = true))
    }

    @Test fun recentlyReceivedTextIsNotSentBack() {
        assertEquals(ImePushDecision.DUPLICATE, decideImePush("a", "b", 1_000, 5_000, true, true, windowMs = 10_000))
        assertEquals(ImePushDecision.SEND, decideImePush("a", "b", 1_000, 20_000, true, true, windowMs = 10_000))
    }

    @Test fun newCopyIsSentOnlyWhenPairedAndAutoSend() {
        assertEquals(ImePushDecision.SEND, decideImePush("a", "b", null, 0, true, true))
        assertEquals(ImePushDecision.SAVE_ONLY, decideImePush("a", "b", null, 0, false, true))
        assertEquals(ImePushDecision.SAVE_ONLY, decideImePush("a", "b", null, 0, true, false))
    }

    @Test fun defaultImeMatchesByPackage() {
        assertTrue(ImeBridgeContract.isDefaultIme("com.cai.clipboardx.ime/com.kingzcheung.xime.service.XimeInputMethodService", "com.cai.clipboardx.ime"))
        assertTrue(ImeBridgeContract.isDefaultIme("com.cai.clipboardx.ime/.Svc", "com.cai.clipboardx.ime"))
        assertFalse(ImeBridgeContract.isDefaultIme("com.google.android.inputmethod.latin/.LatinIME", "com.cai.clipboardx.ime"))
        assertFalse(ImeBridgeContract.isDefaultIme(null, "com.cai.clipboardx.ime"))
        assertFalse(ImeBridgeContract.isDefaultIme("com.cai.clipboardx.ime/.Svc", null))
        assertFalse(ImeBridgeContract.isDefaultIme("com.cai.clipboardx.ime.evil/.Svc", "com.cai.clipboardx.ime"))
    }

    @Test fun limitsAndText() {
        assertEquals(100, ImeBridgeContract.clampLimit(null))
        assertEquals(100, ImeBridgeContract.clampLimit("x"))
        assertEquals(200, ImeBridgeContract.clampLimit("999"))
        assertEquals(1, ImeBridgeContract.clampLimit("-3"))
        assertFalse(ImeBridgeContract.bridgeable(" \n"))
        assertFalse(ImeBridgeContract.bridgeable("a".repeat(ImeBridgeContract.MAX_TEXT_BYTES + 1)))
        assertTrue(ImeBridgeContract.bridgeable("你好"))
    }

    @Test fun remoteSourceMarker() {
        assertTrue(ImeBridgeContract.isRemoteSource(ImeBridgeContract.REMOTE_SOURCE_PREFIX + "abc"))
        assertFalse(ImeBridgeContract.isRemoteSource("com.tencent.mm"))
        assertFalse(ImeBridgeContract.isRemoteSource(null))
    }

    @Test fun recentRemoteIsBounded() {
        val r = RecentRemote(capacity = 2)
        r.note("a", 1); r.note("b", 2); r.note("c", 3)
        assertNull(r.receivedAt("a"))
        assertEquals(3L, r.receivedAt("c"))
    }

    @Test fun connectedMeansSeenRecently() {
        assertFalse(imeBridgeConnected(0, 10))
        assertTrue(imeBridgeConnected(5, 10, freshMs = 100))
        assertFalse(imeBridgeConnected(5, 500, freshMs = 100))
    }
}

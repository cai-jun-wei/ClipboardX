package com.clipboardx.sync

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Background capture without enabling anything: the accessibility service and its config are
 * declared as intended, and the transparent fallback activity reads the clipboard once it has
 * focus. The read goes to a test hook, so history and sync are untouched.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundCaptureTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun tearDown() {
        ClipReadActivity.readHook = null
    }

    @Test
    fun accessibilityServiceIsDeclared() {
        val cn = ComponentName(ctx, ClipCaptureAccessibilityService::class.java)
        val info = ctx.packageManager.getServiceInfo(cn, PackageManager.GET_META_DATA)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", info.permission)
        assertNotNull(info.metaData?.getInt("android.accessibilityservice")?.takeIf { it != 0 })

        val am = ctx.getSystemService(AccessibilityManager::class.java)
        val mine = am.installedAccessibilityServiceList.firstOrNull {
            it.resolveInfo.serviceInfo.packageName == ctx.packageName &&
                it.resolveInfo.serviceInfo.name == ClipCaptureAccessibilityService::class.java.name
        }
        assertNotNull("service should be listed as an installed accessibility service", mine)
        mine!!
        val types = mine.eventTypes
        for (t in listOf(
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
            AccessibilityEvent.TYPE_ANNOUNCEMENT,
        )) {
            assertTrue("missing event type $t", types and t != 0)
        }
        // Low-footprint config: no window content, no content-change or scroll events.
        assertEquals(0, mine.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT)
        assertEquals(0, types and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        assertEquals(0, types and AccessibilityEvent.TYPE_VIEW_SCROLLED)
        assertFalse(mine.loadDescription(ctx.packageManager).isNullOrBlank())
    }

    @Test
    fun serviceIsOffByDefault() {
        assertFalse(KeepAlive.isA11yEnabledInSettings(ctx))
        assertFalse(ClipCaptureAccessibilityService.running)
    }

    @Test
    fun transparentActivityReadsClipboardOnFocus() {
        val text = "bg-capture-${System.nanoTime()} 后台捕获"
        val instr = InstrumentationRegistry.getInstrumentation()
        instr.runOnMainSync {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", text))
        }
        val got = AtomicReference<ClipRead?>()
        val latch = CountDownLatch(1)
        ClipReadActivity.readHook = { r -> got.set(r); latch.countDown() }

        ctx.startActivity(ClipReadActivity.intent(ctx, "com.example.source"))

        assertTrue("ClipReadActivity did not deliver a read", latch.await(15, TimeUnit.SECONDS))
        val read = got.get()
        assertNotNull("clipboard read was empty (no window focus?)", read)
        assertEquals(ClipPayload.Text(text), read!!.payload)
        assertFalse(read.sensitive)
    }
}

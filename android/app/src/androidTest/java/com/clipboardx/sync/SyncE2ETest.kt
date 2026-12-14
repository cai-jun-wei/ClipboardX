package com.clipboardx.sync

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 端到端测试：手机 ↔ 中转 ↔ 电脑。
 * 电脑那一端由 CI 里的 `e2e_peer peer` 扮演，匹配码通过 instrumentation 参数传进来：
 *   -Pandroid.testInstrumentationRunnerArguments.pairCode=XXXXXXXX
 */
@RunWith(AndroidJUnit4::class)
class SyncE2ETest {
    private val tag = "SyncE2E"

    @Test
    fun phoneAndDesktopExchangeTextAndImages() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val code = args.getString("pairCode").orEmpty()
        assumeTrue("没有传入 pairCode，跳过端到端测试", code.isNotBlank())
        val server = args.getString("server") ?: "http://10.0.2.2:8787"

        val prefs = SyncRepository.prefs
        prefs.serverUrl = server
        prefs.pairCode = code
        prefs.deviceName = "安卓模拟器"
        prefs.autoCopy = false
        prefs.autoSendOnOpen = false
        prefs.backgroundSync = false

        // 打开主界面：既是冒烟测试，也让 App 获得焦点（Android 10+ 读剪贴板需要）
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        SyncRepository.hold("e2e")
        SyncRepository.reconnect()
        withTimeout(30_000) { SyncRepository.status.first { it == SyncStatus.Connected } }
        Log.i(tag, "connected to $server room $code")

        // 1. 手机 → 电脑：文字
        assertTrue(SyncRepository.send(ClipPayload.Text("android-hello")).isSuccess)

        // 2. 电脑 → 手机：文字 + 图片（WebSocket 实时推送）
        val items = withTimeout(60_000) {
            SyncRepository.items.first { list ->
                list.any { it.device != prefs.deviceId && it.text == DESKTOP_TEXT } &&
                    list.any { it.device != prefs.deviceId && it.isImage }
            }
        }
        val textItem = items.first { it.text == DESKTOP_TEXT }
        val imageItem = items.first { it.device != prefs.deviceId && it.isImage }
        assertEquals("电脑", textItem.deviceName)
        Log.i(tag, "received desktop text and image #${imageItem.id}")

        // 3. 写入系统剪贴板并读回
        assertTrue(SyncRepository.copyToClipboard(textItem, toast = false).isSuccess)
        delay(300)
        assertEquals(ClipPayload.Text(DESKTOP_TEXT), readClipboard(scenario))

        val file = SyncRepository.imageFile(imageItem)
        val bmp = BitmapFactory.decodeFile(file.absolutePath)
        assertEquals(32, bmp.width)
        assertEquals(24, bmp.height)
        assertTrue(SyncRepository.copyToClipboard(imageItem, toast = false).isSuccess)
        delay(300)
        val clipImage = readClipboard(scenario)
        assertTrue("剪贴板里应该是图片，实际是 $clipImage", clipImage is ClipPayload.Image)

        // 4. 手机 → 电脑：图片 + 结束标记
        val out = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 160, 220)) }
        val png = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertTrue(SyncRepository.send(ClipPayload.Image(png, "image/png")).isSuccess)
        assertTrue(SyncRepository.send(ClipPayload.Text("android-done")).isSuccess)

        SyncRepository.release("e2e")
        scenario.close()
    }

    private fun readClipboard(scenario: ActivityScenario<MainActivity>): ClipPayload? {
        var result: ClipPayload? = null
        scenario.onActivity { result = ClipboardHelper.read(it) }
        return result
    }

    companion object {
        const val DESKTOP_TEXT = "desktop-hello 你好，来自电脑"
    }
}

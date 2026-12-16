package com.clipboardx.sync.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.clipboardx.core.FilterTab
import com.clipboardx.sync.A11yCaptureState
import com.clipboardx.sync.App
import com.clipboardx.sync.ClipPayload
import com.clipboardx.sync.I18n
import com.clipboardx.sync.LocalI18nTick
import com.clipboardx.sync.MediaAccess
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Renders the real screens (seeded Room history, real repositories) under Robolectric native graphics
 * and saves PNGs to `app/build/outputs/roborazzi/` (uploaded by CI as the `android-screenshots` artifact).
 * Also asserts the key desktop-parity elements exist.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val out = "build/outputs/roborazzi"

    private object FakeHost : SettingsHost {
        override fun applyServices() {}
        override fun onLocaleChanged() {}
        override fun pickExport(onUri: (Uri) -> Unit) {}
        override fun pickImport(onUri: (Uri) -> Unit) {}
        override fun unlockVault(onResult: (Boolean) -> Unit) = onResult(false)
        override fun canDrawOverlays() = false
        override fun openOverlayPermission() {}
        override fun isAutofillEnabled() = false
        override fun openAutofillSettings() {}
        override fun accessibilityCaptureState() = A11yCaptureState.Running
        override fun openAccessibilitySettings() {}
        override fun isIgnoringBatteryOptimizations() = true
        override fun requestIgnoreBatteryOptimizations() {}
        override fun openLaunchManagement() {}
        override fun openAppDetails() {}
        override fun screenshotAccess() = MediaAccess.Denied
        override fun requestScreenshotAccess(onResult: (MediaAccess) -> Unit) = onResult(MediaAccess.Denied)
    }

    private data class Ids(val json: Long, val code: Long, val text: Long, val image: Long, val url: Long)

    /** CI downloads Noto Sans SC so Robolectric (which ships no CJK font) can draw Chinese. */
    private val cjk: FontFamily? = System.getenv("CX_CJK_FONT")?.let { File(it) }?.takeIf { it.exists() }?.let {
        FontFamily(androidx.compose.ui.text.font.Font(it))
    }

    private fun seed(): Ids = runBlocking {
        I18n.zh = true
        val h = App.history
        val policy = App.prefs.retention
        val now = System.currentTimeMillis()
        fun t(min: Int) = now - min * 60_000L
        h.ingest(ClipPayload.Text("#3B82F6"), "Figma", policy, t(400))
        h.ingest(ClipPayload.Text("1734236220"), "WindowsTerminal", policy, t(300))
        val url = h.ingest(ClipPayload.Text("https://github.com/cai-jun-wei/ClipboardX/releases?utm_source=chat&tab=assets"), "chrome", policy, t(200))!!
        val text = h.ingest(ClipPayload.Text("明天下午三点在 3 号会议室评审 ClipboardX 安卓端新界面，记得带上测试机（荣耀）。"), "微信", policy, t(150))!!
        val code = h.ingest(
            ClipPayload.Text("fn main() {\n    // 打印问候\n    let name = \"ClipboardX\";\n    println!(\"hello {}\", name);\n    return;\n}"),
            "Code", policy, t(120),
        )!!
        val bmp = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(0xFFDBEAFE.toInt())
            val p = Paint().apply { color = 0xFF2563EB.toInt(); isAntiAlias = true }
            drawRoundRect(40f, 40f, 600f, 360f, 28f, 28f, p)
            p.color = 0xFFFFFFFF.toInt(); p.textSize = 54f
            drawText("ClipboardX OCR", 120f, 220f, p)
        }
        val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val image = h.ingest(ClipPayload.Image(png, "image/png"), "Snipaste", policy, t(60))!!
        h.get(image)?.let { App.db.clips().update(it.copy(ocrText = "ClipboardX OCR\n剪贴板识字示例")) }
        h.ingest(ClipPayload.Text("git push myfork main"), "chrome", policy, t(30))
        val json = h.ingest(
            ClipPayload.Text("""{"code":200,"message":"","account":{"userId":299,"avatar":"","mobile":"15621456712","displayName":"山东瑞金科技股份有限公司","tags":["a","b"],"individual":2}}"""),
            "idea64", policy, t(5),
        )!!
        App.db.clips().setFavorite(text, true)
        h.setAlias(code, "Rust 示例")
        h.pin(url, FilterTab.All)
        Ids(json, code, text, image, url)
    }

    private fun waitTag(tag: String, timeout: Long = 10_000) {
        compose.waitUntil(timeout) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$out/$name.png")
    }

    @Test
    @Config(qualifiers = "w400dp-h860dp-xhdpi", sdk = [34])
    fun phoneScreens() {
        val ids = seed()
        var screen by mutableStateOf("list")
        var dark by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalI18nTick provides 0) {
                ClipboardXTheme(if (dark) ThemeMode.AlwaysDark else ThemeMode.AlwaysLight, ThemeId.ZedOneDark, ThemeId.MinimalLight, UiFontScale.Standard) {
                    ProvideTextStyle(TextStyle(fontFamily = cjk)) {
                        Box(Modifier.fillMaxSize()) {
                            when (screen) {
                                "list" -> HomeScreen(onOpenDetail = {}, onOpenSettings = {}, onUnlockVault = {})
                                "json" -> DetailScreen(ids.json, onBack = {})
                                "code" -> DetailScreen(ids.code, onBack = {})
                                "text" -> DetailScreen(ids.text, onBack = {})
                                "image" -> DetailScreen(ids.image, onBack = {})
                                "url" -> DetailScreen(ids.url, onBack = {})
                                "settings" -> SettingsScreen(FakeHost, onBack = {})
                                "settings-general" -> SettingsScreen(FakeHost, onBack = {}, initial = SettingsSection.General)
                                "settings-about" -> SettingsScreen(FakeHost, onBack = {}, initial = SettingsSection.AboutUpdates)
                            }
                        }
                    }
                }
            }
        }
        waitTag("row-7")
        compose.onNodeWithTag("count").assertExists()
        compose.onNodeWithTag("footer-status").assertExists()
        compose.onNodeWithTag("tab-code").assertExists()
        shot("phone-01-list")

        compose.onNodeWithTag("row-0").performTouchInput { longClick() }
        compose.waitForIdle()
        captureScreenRoboImage("$out/phone-02-list-context-menu.png")

        screen = "json"; waitTag("code-well"); waitTag("act-copy-return")
        shot("phone-03-detail-json")
        screen = "code"; waitTag("code-well")
        shot("phone-04-detail-code")
        screen = "text"; waitTag("act-favorite")
        shot("phone-05-detail-text")
        screen = "image"; waitTag("image-well"); waitTag("ocr-well"); waitTag("blob-loaded")
        shot("phone-06-detail-image")
        screen = "url"; waitTag("act-copy")
        shot("phone-07-detail-url")
        screen = "settings"; waitTag("nav-General")
        shot("phone-08-settings")
        screen = "settings-general"
        shot("phone-09-settings-general")
        screen = "settings-about"
        shot("phone-10-settings-about")

        dark = true
        screen = "list"; waitTag("row-0")
        shot("phone-11-list-dark")
        screen = "json"; waitTag("code-well")
        shot("phone-12-detail-json-dark")
        assertTrue(File("$out/phone-01-list.png").exists() || System.getProperty("roborazzi.test.record") != "true")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi", sdk = [34])
    fun tabletTwoPane() {
        seed()
        compose.setContent {
            CompositionLocalProvider(LocalI18nTick provides 0) {
                ClipboardXTheme(ThemeMode.AlwaysLight, ThemeId.ZedOneDark, ThemeId.MinimalLight, UiFontScale.Standard) {
                    ProvideTextStyle(TextStyle(fontFamily = cjk)) {
                        HomeScreen(onOpenDetail = {}, onOpenSettings = {}, onUnlockVault = {})
                    }
                }
            }
        }
        waitTag("row-0"); waitTag("detail")
        shot("tablet-01-two-pane")
    }
}

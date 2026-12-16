package com.clipboardx.sync

import com.clipboardx.sync.ScreenshotRules.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotRulesTest {
    private val now = 1_797_400_000_000L
    private val nowSec = now / 1000

    private fun row(
        name: String? = "Screenshot_20261216_183000.png",
        path: String? = "Pictures/Screenshots/",
        bucket: String? = "Screenshots",
        addedAgoSec: Long = 2,
        modifiedAgoSec: Long = addedAgoSec,
        pending: Boolean = false,
        id: Long = 42,
    ) = ScreenshotRules.Row(id, name, path, bucket, nowSec - addedAgoSec, nowSec - modifiedAgoSec, pending)

    @Test
    fun aospAndPixelScreenshotPasses() {
        assertEquals(Verdict.Screenshot, ScreenshotRules.classify(row(), now))
    }

    @Test
    fun honorMagicOsAndChineseNamesPass() {
        // Honor / Huawei: DCIM/Screenshots, name carries the foreground package.
        assertEquals(
            Verdict.Screenshot,
            ScreenshotRules.classify(row(name = "Screenshot_20261216_183000_com.tencent.mm.jpg", path = "DCIM/Screenshots/"), now),
        )
        // Chinese folder and name.
        assertEquals(
            Verdict.Screenshot,
            ScreenshotRules.classify(row(name = "截屏2026-12-16 18.30.00.png", path = "Pictures/截屏/", bucket = "截屏"), now),
        )
        assertEquals(
            Verdict.Screenshot,
            ScreenshotRules.classify(row(name = "屏幕截图_20261216.png", path = "DCIM/屏幕截图/", bucket = "屏幕截图"), now),
        )
        // Case-insensitive folder and name.
        assertEquals(Verdict.Screenshot, ScreenshotRules.classify(row(name = "SCREENSHOT_1.PNG", path = "DCIM/SCREENSHOTS/"), now))
    }

    @Test
    fun bucketAloneIsEnoughWithoutRelativePath() {
        // Android 8/9: no RELATIVE_PATH, but DATA (full path) or the bucket still names the folder.
        assertEquals(Verdict.Screenshot, ScreenshotRules.classify(row(path = null, bucket = "Screenshots"), now))
        assertEquals(
            Verdict.Screenshot,
            ScreenshotRules.classify(row(path = "/storage/emulated/0/Pictures/Screenshots/Screenshot_1.png", bucket = null), now),
        )
    }

    @Test
    fun unusualNameInScreenshotFolderNeedsExifCheck() {
        assertEquals(Verdict.NeedsExifCheck, ScreenshotRules.classify(row(name = "1765881000123.png"), now))
        assertEquals(Verdict.NeedsExifCheck, ScreenshotRules.classify(row(name = null), now))
    }

    @Test
    fun cameraFilesAndOtherFoldersAreRejected() {
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(path = "DCIM/Camera/", bucket = "Camera"), now))
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(name = "IMG_20261216_183000.jpg"), now))
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(name = "PXL_20261216_183000.jpg"), now))
        // Images ClipboardX itself saves ("另存 PNG") never look like screenshots.
        assertEquals(
            Verdict.NotScreenshot,
            ScreenshotRules.classify(row(name = "clipboardx_1765881000.png", path = "Pictures/ClipboardX/", bucket = "ClipboardX"), now),
        )
        // WeChat saves received images elsewhere.
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(name = "mmexport1765881000.jpg", path = "Pictures/WeiXin/", bucket = "WeiXin"), now))
    }

    @Test
    fun onlyFreshScreenshotsCount() {
        assertEquals(Verdict.Screenshot, ScreenshotRules.classify(row(addedAgoSec = 9), now))
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(addedAgoSec = 30), now))
        // Old screenshots in the folder (e.g. a gallery sync) are ignored.
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(addedAgoSec = 86_400), now))
    }

    @Test
    fun longScreenshotFinishingLateStillCounts() {
        // Inserted 60 s ago when scrolling capture started, written out just now.
        assertEquals(Verdict.Screenshot, ScreenshotRules.classify(row(addedAgoSec = 60, modifiedAgoSec = 1), now))
        // But not an old file touched again.
        assertEquals(Verdict.NotScreenshot, ScreenshotRules.classify(row(addedAgoSec = 3_600, modifiedAgoSec = 1), now))
    }

    @Test
    fun pendingRowsWait() {
        assertEquals(Verdict.Pending, ScreenshotRules.classify(row(pending = true), now))
        assertEquals(Verdict.Screenshot, ScreenshotRules.classify(row(pending = false), now))
    }

    @Test
    fun cameraExifMeansPhoto() {
        assertTrue(ScreenshotRules.hasCameraExif("HONOR", null))
        assertTrue(ScreenshotRules.hasCameraExif(null, "Pixel 9"))
        assertFalse(ScreenshotRules.hasCameraExif(null, null))
        assertFalse(ScreenshotRules.hasCameraExif(" ", ""))
    }

    @Test
    fun nameHelpers() {
        assertTrue(ScreenshotRules.nameLooksLikeCamera("DSC01234.JPG"))
        assertFalse(ScreenshotRules.nameLooksLikeCamera("image_from_web.png"))
        assertFalse(ScreenshotRules.nameLooksLikeCamera("Screenshot_1.png"))
        assertTrue(ScreenshotRules.nameLooksLikeScreenshot("Screen_Shot_1.png"))
        assertFalse(ScreenshotRules.nameLooksLikeScreenshot("photo.png"))
    }
}

package com.clipboardx.sync

/**
 * Decides whether a MediaStore image row is a screenshot the user just took. Kept free of
 * Android types so the heuristic runs in plain JVM unit tests.
 *
 * The folder is the primary signal: every phone we know of (AOSP, Pixel, Samsung, Xiaomi,
 * Honor / MagicOS, Huawei, OPPO, vivo) saves screenshots under a folder named `Screenshots`,
 * `截屏` or `屏幕截图`. File names vary more, so they are only used to reject files that look
 * like camera shots. Screen size is deliberately not checked, so long (scrolling)
 * screenshots pass.
 */
object ScreenshotRules {
    /** A screenshot counts only if it was added this recently. */
    const val FRESH_WINDOW_MS = 10_000L

    /**
     * Long screenshots are inserted when capture starts and finished (DATE_MODIFIED bumped,
     * IS_PENDING cleared) when the user stops scrolling, which can take a while.
     */
    const val LATE_FINISH_WINDOW_MS = 180_000L

    private val FOLDER_MARKERS = listOf("screenshots", "screenshot", "截屏", "屏幕截图", "截图")
    private val NAME_PREFIXES = listOf("screenshot", "screen_shot", "screen-shot", "截屏", "屏幕截图", "截图", "scrnshot")
    private val CAMERA_PREFIXES = listOf("img", "dsc", "pxl", "mvimg", "vid", "pano", "burst", "portrait", "photo")

    data class Row(
        val id: Long,
        val displayName: String?,
        val relativePath: String?,
        val bucketName: String?,
        /** MediaStore DATE_ADDED / DATE_MODIFIED are in seconds. */
        val dateAddedSec: Long,
        val dateModifiedSec: Long,
        val isPending: Boolean,
    )

    /** RELATIVE_PATH (Android 10+) or the bucket (folder) name names a screenshots folder. */
    fun inScreenshotFolder(relativePath: String?, bucketName: String?): Boolean {
        val haystacks = listOfNotNull(relativePath, bucketName).map { it.lowercase() }
        return haystacks.any { h -> FOLDER_MARKERS.any { h.contains(it) } }
    }

    /** `Screenshot_20261216-183000.png`, `Screenshot_2026…_com.tencent.mm.jpg`, `截屏2026-12-16 …`. */
    fun nameLooksLikeScreenshot(displayName: String?): Boolean {
        val n = displayName?.trim()?.lowercase() ?: return false
        return NAME_PREFIXES.any { n.startsWith(it) }
    }

    /** `IMG_20261216_183000.jpg`, `PXL_…`, `DSC01234.JPG`: a camera file that ended up in the folder. */
    fun nameLooksLikeCamera(displayName: String?): Boolean {
        val n = displayName?.trim()?.lowercase() ?: return false
        return CAMERA_PREFIXES.any { p -> n.startsWith(p) && n.getOrNull(p.length)?.isLetter() != true }
    }

    fun isFresh(row: Row, nowMs: Long): Boolean {
        val added = row.dateAddedSec * 1000
        val modified = row.dateModifiedSec * 1000
        // A little slack for clock rounding (seconds) and files stamped slightly in the future.
        if (added in (nowMs - FRESH_WINDOW_MS)..(nowMs + 5_000)) return true
        return added >= nowMs - LATE_FINISH_WINDOW_MS && modified in (nowMs - FRESH_WINDOW_MS)..(nowMs + 5_000)
    }

    enum class Verdict { Screenshot, NeedsExifCheck, Pending, NotScreenshot }

    /**
     * [Verdict.Screenshot] for a folder + name match. A folder match with an unusual name is
     * [Verdict.NeedsExifCheck]: accept it unless the file has camera EXIF Make/Model.
     */
    fun classify(row: Row, nowMs: Long): Verdict {
        if (!inScreenshotFolder(row.relativePath, row.bucketName)) return Verdict.NotScreenshot
        if (nameLooksLikeCamera(row.displayName)) return Verdict.NotScreenshot
        if (row.isPending) return Verdict.Pending
        if (!isFresh(row, nowMs)) return Verdict.NotScreenshot
        return if (nameLooksLikeScreenshot(row.displayName)) Verdict.Screenshot else Verdict.NeedsExifCheck
    }

    /** Camera EXIF tags mean a photo, not a screenshot. Blank tags count as absent. */
    fun hasCameraExif(make: String?, model: String?): Boolean =
        !make.isNullOrBlank() || !model.isNullOrBlank()
}

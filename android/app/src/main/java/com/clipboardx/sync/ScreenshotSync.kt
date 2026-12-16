package com.clipboardx.sync

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How much of the photo library the user let ClipboardX read. */
enum class MediaAccess { Full, Partial, Denied }

/**
 * Watches MediaStore for new screenshots while [SyncService] runs and uploads each one through
 * the normal image send path ([SyncRepository.send]). Received images live in the app cache,
 * never in MediaStore, so a synced image can never be picked up here again.
 */
class ScreenshotSync(private val context: Context, private val scope: CoroutineScope) {
    private val resolver = context.contentResolver
    private var observer: ContentObserver? = null
    private var debounceJob: Job? = null
    private val scanLock = Mutex()

    /** _IDs already uploaded or rejected; bounded so a long-running service doesn't grow it. */
    private val handled = object : LinkedHashMap<Long, Boolean>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 256
    }

    val isRunning: Boolean get() = observer != null

    fun start() {
        if (observer != null) return
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) = scheduleScan()
        }
        runCatching {
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, o)
            observer = o
            Log.i(TAG, "screenshot watcher started")
        }.onFailure { Log.w(TAG, "screenshot watcher failed to start", it) }
    }

    fun stop() {
        observer?.let { runCatching { resolver.unregisterContentObserver(it) } }
        observer = null
        debounceJob?.cancel()
        debounceJob = null
    }

    /**
     * MediaStore fires several changes per screenshot (insert, then pending → done); coalesce
     * them. Only the wait is cancelled: a scan that started runs to the end, so an upload in
     * flight is never cut off by the next change.
     */
    private fun scheduleScan() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            if (observer == null) return@launch
            scope.launch(Dispatchers.IO) { scanLock.withLock { scan() } }
        }
    }

    private suspend fun scan() {
        val prefs = App.prefs
        if (!prefs.autoSyncScreenshots || !prefs.isPaired) return
        val now = System.currentTimeMillis()
        val rows = runCatching { queryRecent(now) }
            .onFailure { Log.w(TAG, "screenshot query failed", it) }
            .getOrDefault(emptyList())
        for (row in rows.sortedBy { it.dateAddedSec }) {
            if (handled.containsKey(row.id)) continue
            val verdict = ScreenshotRules.classify(row, now)
            // Pending rows are left unmarked: the change that clears IS_PENDING triggers another scan.
            if (verdict == ScreenshotRules.Verdict.Pending) continue
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row.id)
            val accept = when (verdict) {
                ScreenshotRules.Verdict.Screenshot -> true
                ScreenshotRules.Verdict.NeedsExifCheck -> !hasCameraExif(uri)
                else -> false
            }
            handled[row.id] = accept
            if (accept) upload(uri)
        }
    }

    // DATA (the full file path) is deprecated but is the only folder signal before Android 10.
    @Suppress("DEPRECATION")
    private fun queryRecent(nowMs: Long): List<ScreenshotRules.Row> {
        val since = (nowMs - ScreenshotRules.LATE_FINISH_WINDOW_MS) / 1000
        val cols = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            if (Build.VERSION.SDK_INT >= 29) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
                add(MediaStore.Images.Media.IS_PENDING)
            } else {
                add(MediaStore.Images.Media.DATA)
            }
        }.toTypedArray()
        val out = mutableListOf<ScreenshotRules.Row>()
        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            cols,
            "${MediaStore.Images.Media.DATE_ADDED} >= ?",
            arrayOf(since.toString()),
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val iName = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val iBucket = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val iAdded = c.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
            val iModified = c.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            val iPath = if (Build.VERSION.SDK_INT >= 29) {
                c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else {
                c.getColumnIndex(MediaStore.Images.Media.DATA)
            }
            val iPending = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Images.Media.IS_PENDING) else -1
            while (c.moveToNext() && out.size < MAX_ROWS) {
                out += ScreenshotRules.Row(
                    id = c.getLong(iId),
                    displayName = if (iName >= 0) c.getString(iName) else null,
                    relativePath = if (iPath >= 0) c.getString(iPath) else null,
                    bucketName = if (iBucket >= 0) c.getString(iBucket) else null,
                    dateAddedSec = if (iAdded >= 0) c.getLong(iAdded) else 0L,
                    dateModifiedSec = if (iModified >= 0) c.getLong(iModified) else 0L,
                    isPending = iPending >= 0 && c.getInt(iPending) == 1,
                )
            }
        }
        return out
    }

    private fun hasCameraExif(uri: Uri): Boolean = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            val exif = ExifInterface(input)
            ScreenshotRules.hasCameraExif(exif.getAttribute(ExifInterface.TAG_MAKE), exif.getAttribute(ExifInterface.TAG_MODEL))
        } ?: false
    }.getOrDefault(false)

    private suspend fun upload(uri: Uri) {
        val payload = runCatching {
            val mime = resolver.getType(uri) ?: "image/png"
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            ClipboardHelper.prepareImage(bytes, mime)
        }.onFailure { Log.w(TAG, "reading screenshot failed", it) }.getOrNull() ?: return
        SyncRepository.send(payload, recordInHistory = true).fold(
            onSuccess = {
                Log.i(TAG, "screenshot sent as item #${it.id}")
                App.toast(I18n.t("toast.screenshot_sent"))
            },
            onFailure = {
                Log.w(TAG, "screenshot upload failed", it)
                App.toast(I18n.t("toast.send_failed", "msg" to it.message))
            },
        )
    }

    companion object {
        private const val TAG = "ScreenshotSync"
        private const val DEBOUNCE_MS = 600L
        private const val MAX_ROWS = 20

        /** The permissions to request when the user turns screenshot sync on. */
        fun permissionsToRequest(): Array<String> = when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        /** Android 14 "Select photos" grants only READ_MEDIA_VISUAL_USER_SELECTED: new screenshots stay invisible. */
        fun access(context: Context): MediaAccess {
            fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
            return when {
                Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) -> MediaAccess.Full
                Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.Partial
                Build.VERSION.SDK_INT < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> MediaAccess.Full
                else -> MediaAccess.Denied
            }
        }
    }
}

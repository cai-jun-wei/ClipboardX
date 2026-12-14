package com.clipboardx.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.clipboardx.core.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Checks this fork's GitHub Releases (`cai-jun-wei/ClipboardX`, latest) for a newer APK,
 * downloads `clipboardx-android.apk`, verifies it against `SHA256SUMS.txt` and hands it to
 * the system installer.
 */
object Updater {
    const val REPO = "cai-jun-wei/ClipboardX"
    const val APK_ASSET = "clipboardx-android.apk"
    private const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(
        val version: String,
        val tag: String,
        val notes: String,
        val htmlUrl: String,
        val apkUrl: String?,
        val apkSize: Long,
        val sumsUrl: String?,
    )

    /** Compares dotted versions numerically ("0.10.0" > "0.9.3"); pre-release suffixes sort lower. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String): Pair<List<Int>, String> {
            val clean = v.trim().removePrefix("v").removePrefix("V")
            val main = clean.substringBefore('-')
            val pre = clean.substringAfter('-', "")
            return main.split('.').map { it.toIntOrNull() ?: 0 } to pre
        }
        val (pa, prea) = parts(a)
        val (pb, preb) = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            prea.isEmpty() && preb.isNotEmpty() -> 1
            prea.isNotEmpty() && preb.isEmpty() -> -1
            else -> prea.compareTo(preb)
        }
    }

    suspend fun latest(): Release = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(LATEST_API).header("Accept", "application/vnd.github+json").build()
        Api.client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException("GitHub HTTP ${resp.code}")
            val o = JSONObject(body)
            val tag = o.getString("tag_name")
            val assets = o.optJSONArray("assets")
            var apk: String? = null
            var size = 0L
            var sums: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    when (a.optString("name")) {
                        APK_ASSET -> { apk = a.optString("browser_download_url"); size = a.optLong("size") }
                        "SHA256SUMS.txt" -> sums = a.optString("browser_download_url")
                    }
                }
            }
            Release(tag.removePrefix("v"), tag, o.optString("body"), o.optString("html_url"), apk, size, sums)
        }
    }

    fun isNewer(r: Release): Boolean = compareVersions(r.version, BuildConfig.VERSION_NAME) > 0

    /** Downloads the APK into the app cache, verifying SHA-256 when the release lists it. */
    suspend fun download(context: Context, r: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val url = r.apkUrl ?: throw ApiException("no $APK_ASSET in ${r.tag}")
        val expected = r.sumsUrl?.let { sumsUrl ->
            runCatching {
                Api.client.newCall(Request.Builder().url(sumsUrl).build()).execute().use { resp ->
                    resp.body?.string().orEmpty().lineSequence()
                        .map { it.trim().split(Regex("\\s+"), limit = 2) }
                        .firstOrNull { it.size == 2 && it[1].trimStart('*') == APK_ASSET }?.get(0)?.lowercase()
                }
            }.getOrNull()
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "clipboardx-${r.version}.apk")
        val tmp = File(dir, out.name + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        Api.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException("HTTP ${resp.code}")
            val body = resp.body ?: throw ApiException("empty body")
            val total = body.contentLength().takeIf { it > 0 } ?: r.apkSize
            body.byteStream().use { input ->
                tmp.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(((done * 100) / total).toInt())
                    }
                }
            }
        }
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        if (expected != null && expected != actual) {
            tmp.delete()
            throw SecurityException(I18n.t("settings.about.verify_failed"))
        }
        tmp.renameTo(out)
        out
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    @Suppress("unused")
    private fun sha256(f: File) = Hashing.sha256Hex(f.readBytes())
}

package com.clipboardx.sync.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clipboardx.core.ClipKind
import com.clipboardx.core.Search
import com.clipboardx.core.SmartSubtype
import com.clipboardx.sync.App
import com.clipboardx.sync.I18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 22x22-style type tile with the desktop's badge glyphs and tints. */
@Composable
fun TypeBadge(kind: ClipKind, subtype: SmartSubtype, colorHex: String?, size: Dp = 34.dp) {
    val x = LocalExtraColors.current
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when {
        kind == ClipKind.Image -> x.greenSoft to x.green
        kind == ClipKind.Files -> x.amberSoft to x.amber
        subtype == SmartSubtype.Color -> (colorHex?.let { parseColor(it) } ?: x.purpleSoft) to Color.Transparent
        subtype == SmartSubtype.Code || subtype == SmartSubtype.Json || subtype == SmartSubtype.Jwt -> x.purpleSoft to x.purple
        subtype == SmartSubtype.Url -> x.blueSoft to cs.primary
        else -> cs.surfaceVariant to cs.onSurfaceVariant
    }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        if (fg != Color.Transparent) {
            Text(subtype.badge(kind), color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
    }
}

fun parseColor(hex: String): Color? = runCatching {
    val h = hex.removePrefix("#")
    Color(0xFF000000 or h.substring(0, 6).toLong(16))
}.getOrNull()

/** Text with every search hit highlighted (desktop `highlight_match_ranges`). */
fun highlighted(text: String, query: String, color: Color): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val ranges = Search.highlightRanges(text, query)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var pos = 0
        for (r in ranges) {
            if (r.first > pos) append(text.substring(pos, r.first))
            withStyle(SpanStyle(background = color, fontWeight = FontWeight.SemiBold)) { append(text.substring(r.first, r.last + 1)) }
            pos = r.last + 1
        }
        if (pos < text.length) append(text.substring(pos))
    }
}

fun relativeTime(ms: Long): String {
    val now = System.currentTimeMillis()
    if (now - ms < 60_000) return I18n.t("preview.just_now")
    return DateUtils.getRelativeTimeSpanString(ms, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

/** Decodes a blob (thumbnail or full image) off the main thread, cached. */
/** Test hook: screenshot tests supply bitmaps without a repository. */
val LocalBlobLoader = staticCompositionLocalOf<((String) -> Bitmap?)?> { null }

@Composable
fun BlobImage(hash: String?, modifier: Modifier, maxEdge: Int = 640, contentScale: ContentScale = ContentScale.Crop) {
    val loader = LocalBlobLoader.current
    var bmp by remember(hash) { mutableStateOf(hash?.let { h -> loader?.invoke(h) ?: thumbCache.get("$h@$maxEdge") }) }
    LaunchedEffect(hash) {
        if (hash == null || bmp != null) return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) {
            val f = App.history.blobFile(hash)
            if (!f.exists()) return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.also { thumbCache.put("$hash@$maxEdge", it) }
        }
    }
    val b = bmp
    if (b != null) {
        Image(b.asImageBitmap(), contentDescription = null, modifier = modifier.testTag("blob-loaded"), contentScale = contentScale)
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant))
    }
}

/** Settings section header (desktop `section_header`: 10px Medium, text/muted). */
@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = LocalCx.current.textMuted,
        modifier = Modifier.padding(start = 2.dp, top = 18.dp, bottom = 8.dp),
    )
}

/** Desktop `toggle_switch`: pill track, accent blue when on, bg/elevated when off. */
@Composable
fun CxToggle(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalCx.current
    Box(
        modifier.size(width = 40.dp, height = 23.dp).clip(RoundedCornerShape(50)).background(if (checked) p.blue else p.bgElevated)
            .clickable { onChange(!checked) }.padding(2.5.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(18.dp).clip(RoundedCornerShape(50)).background(Color.White))
    }
}

/** Desktop `clean_toggle_row`. */
@Composable
fun SwitchRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalCx.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = p.textPrimary)
            if (sub != null) Text(sub, fontSize = 12.sp, lineHeight = 16.sp, color = p.textMuted)
        }
        Spacer(Modifier.width(12.dp))
        CxToggle(checked, onChange)
    }
}

@Composable
fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(key, fontSize = 12.sp, color = LocalCx.current.textMuted, modifier = Modifier.width(96.dp))
        Text(value, fontSize = 12.sp, color = LocalCx.current.textPrimary)
    }
}

/** Primary settings button (accent blue, radius 8). */
@Composable
fun CxButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val p = LocalCx.current
    CxButtonBase(onClick, modifier, enabled, p.blue, p.onPrimary, content)
}

/** Secondary settings button (bg/elevated, text/secondary). */
@Composable
fun CxOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val p = LocalCx.current
    CxButtonBase(onClick, modifier, enabled, p.bgElevated, p.textPrimary, content)
}

@Composable
private fun CxButtonBase(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, bg: Color, fg: Color, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.padding(vertical = 4.dp).alpha(if (enabled) 1f else 0.5f).heightIn(min = 38.dp).clip(RoundedCornerShape(8.dp)).background(bg)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides fg,
            LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
        ) { content() }
    }
}

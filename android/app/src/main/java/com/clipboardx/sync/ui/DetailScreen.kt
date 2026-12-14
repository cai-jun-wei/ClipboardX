package com.clipboardx.sync.ui

import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clipboardx.core.ClipKind
import com.clipboardx.core.FilterTab
import com.clipboardx.core.Inspector
import com.clipboardx.core.SmartSubtype
import com.clipboardx.sync.App
import com.clipboardx.sync.Capture
import com.clipboardx.sync.ClipActions
import com.clipboardx.sync.ClipPayload
import com.clipboardx.sync.I18n
import com.clipboardx.sync.data.ClipEntity
import com.clipboardx.sync.data.HistoryRepository
import com.clipboardx.sync.tr
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Smart previews (desktop `history/preview.rs`): color, URL, JSON, code, timestamp, JWT, Base64, image. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entity by App.history.observe(id).collectAsState(initial = null)
    val e = entity
    var full by remember(id) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(e?.id, e?.payloadInline) {
        if (e != null) full = withContext(Dispatchers.IO) { App.history.fullText(e) }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(e?.let { SmartSubtype.parse(it.subtype).badge(ClipKind.parse(it.kind) ?: ClipKind.Text) } ?: "") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("settings.back")) } },
            actions = {
                if (e != null) {
                    IconButton(onClick = { scope.launch { App.history.toggleFavorite(e.id) } }) {
                        Icon(if (e.isFavorite) Icons.Default.Star else Icons.Default.StarBorder, null, tint = if (e.isFavorite) LocalExtraColors.current.amber else MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = { scope.launch { if (e.pinOrder != null) App.history.unpin(e.id) else App.history.pin(e.id, FilterTab.All) } }) {
                        Icon(if (e.pinOrder != null) Icons.Default.PushPin else Icons.Outlined.PushPin, null)
                    }
                    IconButton(onClick = { scope.launch { App.history.delete(listOf(e.id)); onBack() } }) { Icon(Icons.Default.Delete, tr("preview.delete")) }
                }
            },
        )
    }) { pad ->
        if (e == null) return@Scaffold
        val kind = ClipKind.parse(e.kind) ?: ClipKind.Text
        val subtype = SmartSubtype.parse(e.subtype)
        val meta = remember(e.metaJson) { runCatching { JSONObject(e.metaJson) }.getOrNull() ?: JSONObject() }
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            AliasEditor(e)
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { scope.launch { if (ClipActions.copy(context, e)) App.toast(I18n.t("preview.copied")) } }, label = { Text(tr("preview.copy")) })
                if (kind == ClipKind.RichText || kind == ClipKind.Files) {
                    AssistChip(onClick = { scope.launch { if (ClipActions.copy(context, e, plain = true)) App.toast(I18n.t("preview.copied")) } }, label = { Text(tr("preview.copy_plain")) })
                }
                if (kind == ClipKind.Image) {
                    AssistChip(onClick = { scope.launch { ClipActions.shareImage(context, e) } }, label = { Text(tr("preview.share")) })
                }
                if (kind == ClipKind.Text) AssistChip(onClick = { editing = true }, label = { Text(tr("preview.edit")) })
            }
            Spacer(Modifier.height(12.dp))
            when {
                kind == ClipKind.Image -> ImagePreview(e)
                kind == ClipKind.Files -> FilesPreview(e)
                kind == ClipKind.RichText -> RichPreview(e, full ?: e.searchText)
                else -> TextPreview(subtype, e.detectedLang, full ?: e.previewText, meta.optString("color_hex").takeIf { it.startsWith("#") })
            }
            Spacer(Modifier.height(16.dp))
            InfoBlock(e, meta)
        }
    }

    if (editing && e != null) {
        var text by remember { mutableStateOf(full ?: "") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(tr("preview.edit")) },
            text = { OutlinedTextField(text, { text = it }, minLines = 6, modifier = Modifier.heightIn(max = 360.dp), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)) },
            confirmButton = {
                TextButton(onClick = {
                    editing = false
                    scope.launch {
                        Capture.save(ClipPayload.Text(text), "ClipboardX", send = false)
                        App.toast(I18n.t("toast.saved"))
                    }
                }) { Text(tr("preview.save_as_new")) }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(tr("common.cancel")) } },
        )
    }
}

@Composable
private fun AliasEditor(e: ClipEntity) {
    val scope = rememberCoroutineScope()
    var alias by remember(e.id) { mutableStateOf(e.alias) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(alias, { alias = it }, label = { Text(tr("preview.alias")) }, placeholder = { Text(tr("preview.alias_placeholder")) }, singleLine = true, modifier = Modifier.weight(1f))
        if (alias != e.alias) TextButton(onClick = { scope.launch { App.history.setAlias(e.id, alias) } }) { Text(tr("preview.alias_save")) }
    }
}

@Composable
private fun CodeBox(text: String, maxHeight: Int = 420) {
    SelectionContainer {
        Box(
            Modifier.fillMaxWidth().heightIn(max = maxHeight.dp).clip(RoundedCornerShape(10.dp))
                .background(LocalExtraColors.current.code).verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState()).padding(12.dp),
        ) {
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PlainBox(text: String) {
    SelectionContainer {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp),
        )
    }
}

fun prettyJson(raw: String): String? = runCatching {
    GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create().toJson(JsonParser.parseString(raw))
}.getOrNull()

fun decodeBase64Url(seg: String): String? = runCatching {
    String(Base64.decode(seg, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)
}.getOrNull()

fun formatInstant(ms: Long, utc: Boolean = false): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).apply { if (utc) timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms)) +
        if (utc) " UTC" else " " + TimeZone.getDefault().getDisplayName(false, TimeZone.SHORT)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextPreview(subtype: SmartSubtype, lang: String?, text: String, colorHex: String?) {
    val context = LocalContext.current
    when (subtype) {
        SmartSubtype.Color -> {
            val hex = colorHex ?: Inspector.parseHexColorNormalized(text)
            val color = hex?.let { parseColor(it) }
            if (color != null && hex != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)).background(color))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        val v = hex.removePrefix("#").toLong(16)
                        val r = (v shr 16) and 0xFF; val g = (v shr 8) and 0xFF; val b = v and 0xFF
                        for (s in listOf(hex, "rgb($r, $g, $b)", text.trim())) {
                            Text(s, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { ClipActions.copyText(context, s); App.toast(I18n.t("preview.copied")) }.padding(vertical = 4.dp))
                        }
                    }
                }
            } else PlainBox(text)
        }
        SmartSubtype.Url -> {
            val url = text.trim()
            PlainBox(url)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }, label = { Text(tr("url.open_browser")) })
                AssistChip(onClick = { ClipActions.copyText(context, Inspector.stripTrackingParams(url)); App.toast(I18n.t("preview.copied")) }, label = { Text(tr("url.copy_clean")) })
            }
            val params = remember(url) { runCatching { Uri.parse(url).let { u -> u.queryParameterNames.map { it to (u.getQueryParameter(it) ?: "") } } }.getOrDefault(emptyList()) }
            if (params.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(tr("preview.url_params_title"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for ((k, v) in params) {
                    Row(Modifier.fillMaxWidth().clickable { ClipActions.copyText(context, v); App.toast(I18n.t("preview.copied")) }.padding(vertical = 4.dp)) {
                        Text(k, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(120.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(v, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        SmartSubtype.Json -> {
            val pretty = remember(text) { prettyJson(text) ?: text }
            CodeBox(pretty)
            Spacer(Modifier.height(8.dp))
            AssistChip(onClick = { ClipActions.copyText(context, pretty); App.toast(I18n.t("preview.copied")) }, label = { Text(tr("preview.copy_formatted")) })
        }
        SmartSubtype.Code -> {
            if (lang != null) Text(lang, style = MaterialTheme.typography.labelMedium, color = LocalExtraColors.current.purple)
            CodeBox(text)
        }
        SmartSubtype.Timestamp -> {
            val v = text.trim().toLongOrNull() ?: 0L
            val ms = if (text.trim().length == 10) v * 1000 else v
            PlainBox(text.trim())
            Spacer(Modifier.height(8.dp))
            KeyValue(tr("preview.local_time"), formatInstant(ms))
            KeyValue(tr("preview.utc_time"), formatInstant(ms, utc = true))
            KeyValue("", relativeTime(ms))
        }
        SmartSubtype.Jwt -> {
            val parts = text.trim().split('.')
            val header = decodeBase64Url(parts.getOrElse(0) { "" })
            val payload = decodeBase64Url(parts.getOrElse(1) { "" })
            val exp = payload?.let { runCatching { JSONObject(it).optLong("exp", 0L) }.getOrNull() } ?: 0L
            if (exp > 0) {
                val expired = exp * 1000 < System.currentTimeMillis()
                Text(
                    tr(if (expired) "preview.jwt_expired" else "preview.jwt_valid") + " · exp " + formatInstant(exp * 1000),
                    color = if (expired) MaterialTheme.colorScheme.error else LocalExtraColors.current.green,
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(Modifier.height(6.dp))
            }
            Text(tr("preview.jwt_header"), style = MaterialTheme.typography.labelMedium)
            CodeBox(header?.let { prettyJson(it) ?: it } ?: "?", 200)
            Spacer(Modifier.height(8.dp))
            Text(tr("preview.jwt_payload"), style = MaterialTheme.typography.labelMedium)
            val pp = payload?.let { prettyJson(it) ?: it } ?: "?"
            CodeBox(pp)
            Spacer(Modifier.height(8.dp))
            AssistChip(onClick = { ClipActions.copyText(context, pp); App.toast(I18n.t("preview.copied")) }, label = { Text(tr("preview.copy_decoded")) })
        }
        SmartSubtype.Base64 -> {
            CodeBox(text, 160)
            val decoded = remember(text) {
                val body = Inspector.parseDataImageUri(text.trim())?.second ?: text.trim()
                Inspector.decodeStandardB64(body.take(64 * 1024))?.let { b ->
                    runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrNull()
                }
            }
            if (decoded != null) {
                Spacer(Modifier.height(8.dp))
                Text(tr("preview.decoded"), style = MaterialTheme.typography.labelMedium)
                CodeBox(decoded, 240)
                AssistChip(onClick = { ClipActions.copyText(context, decoded); App.toast(I18n.t("preview.copied")) }, label = { Text(tr("preview.copy_decoded")) })
            }
        }
        SmartSubtype.Plain -> PlainBox(text)
    }
}

@Composable
private fun ImagePreview(e: ClipEntity) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
    }
    Box(Modifier.fillMaxWidth().height(360.dp).clip(RoundedCornerShape(10.dp)).background(LocalExtraColors.current.code).transformable(state)) {
        BlobImage(
            e.blobRef,
            Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            maxEdge = 2048,
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun FilesPreview(e: ClipEntity) {
    val paths = remember(e.payloadInline) {
        runCatching { org.json.JSONArray(e.payloadInline ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
    }
    for (p in paths) PlainBox(p)
    Spacer(Modifier.height(6.dp))
    Text(tr("preview.files_note"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RichPreview(e: ClipEntity, plain: String) {
    val html = remember(e.payloadInline) { runCatching { JSONObject(e.payloadInline ?: "{}").optString("html") }.getOrNull().orEmpty() }
    PlainBox(plain)
    if (html.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(tr("preview.html"), style = MaterialTheme.typography.labelMedium)
        CodeBox(html, 240)
    }
}

@Composable
private fun InfoBlock(e: ClipEntity, meta: JSONObject) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp)) {
        KeyValue(tr("preview.source"), e.sourceAppName ?: "—")
        KeyValue(tr("preview.size"), HistoryRepository.formatBytes(e.byteSize))
        KeyValue(tr("preview.time"), formatInstant(e.updatedAt))
        if (meta.has("chars")) KeyValue(tr("preview.chars_lines"), "${meta.optInt("chars")} / ${meta.optInt("lines")}")
        if (meta.has("width")) KeyValue("W × H", "${meta.optInt("width")} × ${meta.optInt("height")} · ${meta.optString("format")}")
        KeyValue("SHA-256", e.contentHash.take(16) + "…")
    }
}

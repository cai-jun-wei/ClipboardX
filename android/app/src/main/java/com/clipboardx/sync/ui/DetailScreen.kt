package com.clipboardx.sync.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput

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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Everything the preview card can ask its host to do (desktop `PreviewCallbacks`). */
data class DetailCallbacks(
    val onBack: (() -> Unit)? = null,
    val copy: (plain: Boolean) -> Unit = {},
    val copyAndReturn: () -> Unit = {},
    val copySnippet: (key: String, text: String) -> Unit = { _, _ -> },
    val toggleFavorite: () -> Unit = {},
    val togglePin: () -> Unit = {},
    val editAlias: () -> Unit = {},
    val editGroup: () -> Unit = {},
    val editContent: () -> Unit = {},
    val delete: () -> Unit = {},
    val shareImage: () -> Unit = {},
    val saveImage: () -> Unit = {},
    val openUrl: (String) -> Unit = {},
)

/** Full-screen detail on phones: same card as the desktop right pane. */
@Composable
fun DetailScreen(id: Long, onBack: () -> Unit, onCopyAndReturn: () -> Unit = {}) {
    Box(Modifier.fillMaxSize().background(LocalCx.current.bgSurface).windowInsetsPadding(WindowInsets.safeDrawing)) {
        DetailPane(id, onBack = onBack, onCopyAndReturn = onCopyAndReturn, onDeleted = onBack, modifier = Modifier.fillMaxSize())
    }
}

/** Loads one item and wires the preview card to the repository (phone screen and tablet right pane). */
@Composable
fun DetailPane(
    id: Long,
    onBack: (() -> Unit)?,
    onCopyAndReturn: () -> Unit,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entity by remember(id) { App.history.observe(id) }.collectAsState(initial = null)
    val groups by App.history.groups.collectAsState(initial = emptyList())
    val e = entity
    var full by remember(id) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var aliasOpen by remember { mutableStateOf(false) }
    var groupOpen by remember { mutableStateOf(false) }
    var done by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(e?.id, e?.payloadInline) {
        if (e != null) full = withContext(Dispatchers.IO) { App.history.fullText(e) }
    }
    LaunchedEffect(done) {
        if (done != null) { delay(1500); done = null }
    }
    if (e == null) {
        DetailIdle(modifier)
        return
    }
    val cb = DetailCallbacks(
        onBack = onBack,
        copy = { plain ->
            scope.launch {
                if (ClipActions.copy(context, e, plain)) {
                    done = if (plain) "plain" else "copy"
                    App.toast(I18n.t("preview.copied"))
                }
            }
        },
        copyAndReturn = {
            scope.launch { if (ClipActions.copy(context, e)) { App.toast(I18n.t("preview.copied")); onCopyAndReturn() } }
        },
        copySnippet = { key, text -> ClipActions.copyText(context, text); done = key; App.toast(I18n.t("preview.copied")) },
        toggleFavorite = { scope.launch { App.history.toggleFavorite(e.id) } },
        togglePin = { scope.launch { if (e.pinOrder != null) App.history.unpin(e.id) else App.history.pin(e.id, FilterTab.All) } },
        editAlias = { aliasOpen = true },
        editGroup = { groupOpen = true },
        editContent = { editing = true },
        delete = { scope.launch { App.history.delete(listOf(e.id)); onDeleted() } },
        shareImage = { scope.launch { ClipActions.shareImage(context, e) } },
        saveImage = {
            scope.launch {
                if (ClipActions.saveImage(context, e)) { done = "save"; App.toast(I18n.t("toast.image_saved")) }
                else App.toast(I18n.t("toast.image_save_failed"))
            }
        },
        openUrl = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
    )
    DetailContent(e, full ?: e.previewText, groups.firstOrNull { it.id == e.groupId }?.name, done, cb, modifier)

    if (editing) EditContentDialog(full ?: "", onDismiss = { editing = false })
    if (aliasOpen) {
        TextPromptDialog(tr("context_menu.edit_alias"), e.alias, tr("preview.alias_placeholder"), onDismiss = { aliasOpen = false }) { v ->
            aliasOpen = false
            scope.launch { App.history.setAlias(e.id, v) }
        }
    }
    if (groupOpen) {
        GroupPickerDialog(groups, e.groupId, onDismiss = { groupOpen = false }) { gid ->
            groupOpen = false
            scope.launch { App.history.assignGroup(e.id, gid) }
        }
    }
}

/** Desktop "编辑内容": edits the text and saves it as a new history item. */
@Composable
fun EditContentDialog(initial: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LocalCx.current.bgSurface,
        title = { Text(tr("preview.edit")) },
        text = {
            OutlinedTextField(
                text, { text = it }, minLines = 6, modifier = Modifier.heightIn(max = 360.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = MonoFont, fontSize = 13.sp, color = LocalCx.current.textPrimary),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                scope.launch {
                    Capture.save(ClipPayload.Text(text), "ClipboardX", send = false)
                    App.toast(I18n.t("toast.saved"))
                }
            }) { Text(tr("preview.save_as_new")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("common.cancel")) } },
    )
}

/** Empty right pane (desktop `preview.idle_*` with the CX badge). */
@Composable
fun DetailIdle(modifier: Modifier = Modifier, title: String = tr("preview.idle_title_phone"), hint: String = tr("preview.idle_hint_phone")) {
    val p = LocalCx.current
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(p.bgElevated), contentAlignment = Alignment.Center) {
            Text("CX", fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = p.blue)
        }
        Spacer(Modifier.height(8.dp))
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = p.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(hint, fontSize = 12.sp, color = p.textMuted, textAlign = TextAlign.Center)
    }
}

/** Precomputed preview data (desktop `PreparedPreview`). */
private class Prepared(val text: String, val formatted: String, val lines: List<String>, val chars: Int)

private fun prepare(e: ClipEntity, text: String): Prepared {
    val subtype = SmartSubtype.parse(e.subtype)
    val formatted = if (subtype == SmartSubtype.Json) prettyJson(text) ?: text else text
    return Prepared(text, formatted, formatted.lines(), text.length)
}

/** Stateless preview card: header meta + chips, smart body, bottom action bar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailContent(
    e: ClipEntity,
    text: String,
    groupName: String?,
    doneKey: String?,
    cb: DetailCallbacks,
    modifier: Modifier = Modifier,
) {
    val p = LocalCx.current
    val kind = ClipKind.parse(e.kind) ?: ClipKind.Text
    val subtype = SmartSubtype.parse(e.subtype)
    val meta = remember(e.metaJson) { runCatching { JSONObject(e.metaJson) }.getOrNull() ?: JSONObject() }
    val prep = remember(e.id, text) { prepare(e, text) }
    var actualSize by remember(e.id) { mutableStateOf(false) }
    var folded by remember(e.id) { mutableStateOf<Set<Int>>(emptySet()) }
    val isCode = kind != ClipKind.Image && kind != ClipKind.Files && (subtype == SmartSubtype.Json || subtype == SmartSubtype.Code)
    val foldBlocks = remember(prep) {
        if (subtype == SmartSubtype.Json && prep.lines.size in 3..4000) jsonFoldBlocks(prep.lines) else emptyMap()
    }

    Column(modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp).testTag("detail")) {
        // ---- header (desktop render_clean_top_meta) ----
        val (label, dot) = kindLabel(kind, subtype)
        val alias = e.alias.trim()
        Row(verticalAlignment = Alignment.CenterVertically) {
            cb.onBack?.let { back ->
                CxIconButton(AppIcon.Back, onClick = back, tint = p.textSecondary, contentDescription = tr("settings.back"))
                Spacer(Modifier.width(4.dp))
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                CxDot(dot)
                Spacer(Modifier.width(7.dp))
                Text(
                    alias.ifEmpty { label },
                    fontSize = 15.sp,
                    fontWeight = if (alias.isNotEmpty()) FontWeight.Bold else FontWeight.Medium,
                    color = p.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (alias.isEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text("· ${e.sourceAppName ?: "System"}", fontSize = 13.sp, color = p.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
                if (groupName != null) {
                    Spacer(Modifier.width(6.dp))
                    CxChip(groupName, onClick = cb.editGroup, bg = p.blueSoft, fg = p.blue)
                }
            }
            CxIconButton(
                vector = if (e.pinOrder != null) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                onClick = cb.togglePin,
                tint = if (e.pinOrder != null) p.blue else p.textMuted,
                bg = if (e.pinOrder != null) p.blueSoft else androidx.compose.ui.graphics.Color.Transparent,
                contentDescription = tr(if (e.pinOrder != null) "context_menu.unpin" else "context_menu.pin"),
            )
        }
        Spacer(Modifier.height(4.dp))
        val metric = when {
            isCode -> tr("preview.lines_metric", "count" to prep.lines.size)
            (kind == ClipKind.Text || kind == ClipKind.RichText) && subtype != SmartSubtype.Color -> "${prep.chars} ch"
            else -> HistoryRepository.formatBytes(e.byteSize)
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("${formatClipTime(e.updatedAt)} · $metric", fontSize = 12.sp, color = p.textMuted, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 4.dp))
            when {
                kind == ClipKind.Image -> {
                    CxChip(tr(if (actualSize) "preview.actual_scale" else "preview.fit_scale"), onClick = { actualSize = !actualSize })
                    CxChip(if (doneKey == "save") tr("preview.saved") else tr("preview.save_png"), onClick = cb.saveImage, done = doneKey == "save")
                    CxChip(tr("preview.share"), onClick = cb.shareImage)
                }
                isCode -> {
                    if (foldBlocks.isNotEmpty()) {
                        CxChip(tr("preview.fold_all"), onClick = { folded = foldBlocks.keys.filter { it > 0 }.toSet().ifEmpty { foldBlocks.keys } }, bg = androidx.compose.ui.graphics.Color.Transparent, fg = p.textMuted)
                        CxChip(tr("preview.unfold_all"), onClick = { folded = emptySet() }, bg = androidx.compose.ui.graphics.Color.Transparent, fg = p.textMuted)
                    }
                    val key = "top-code"
                    CxChip(
                        if (doneKey == key) tr("preview.copied") else tr(if (subtype == SmartSubtype.Json) "preview.copy_formatted" else "preview.copy"),
                        onClick = { cb.copySnippet(key, prep.formatted) },
                        done = doneKey == key,
                    )
                }
                subtype == SmartSubtype.Url && kind != ClipKind.Files -> {
                    val key = "top-url"
                    CxChip(
                        if (doneKey == key) tr("preview.copied") else tr("url.copy_clean"),
                        onClick = { cb.copySnippet(key, Inspector.stripTrackingParams(prep.text.trim())) },
                        done = doneKey == key,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        // ---- body (desktop render_main_section) ----
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                kind == ClipKind.Image -> ImageMain(e, meta, actualSize, doneKey, cb)
                kind == ClipKind.Files -> ScrollBody { FilesMain(e) }
                isCode -> CodeMain(e, subtype, prep, foldBlocks, folded, { folded = it })
                kind == ClipKind.RichText -> ScrollBody { RichMain(e, prep.text) }
                else -> ScrollBody { TextMain(subtype, prep.text, meta.optString("color_hex").takeIf { it.startsWith("#") }, doneKey, cb) }
            }
        }
        Spacer(Modifier.height(10.dp))

        // ---- action bar (desktop render_clean_action_bar) ----
        ActionBar(e, kind, subtype, prep.text, doneKey, cb)
    }
}

@Composable
private fun ScrollBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), content = content)
}

@Composable
private fun ActionBar(e: ClipEntity, kind: ClipKind, subtype: SmartSubtype, text: String, doneKey: String?, cb: DetailCallbacks) {
    val p = LocalCx.current
    val editable = kind == ClipKind.Text || kind == ClipKind.RichText
    val isUrl = editable && subtype == SmartSubtype.Url
    val showPlain = kind == ClipKind.RichText || subtype == SmartSubtype.Json || subtype == SmartSubtype.Code
    val left: @Composable () -> Unit = {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            CxTextAction(tr(if (e.isFavorite) "footer.favorited_state" else "footer.favorite"), if (e.isFavorite) p.amber else p.textMuted, cb.toggleFavorite, Modifier.testTag("act-favorite"))
            CxTextAction(tr("preview.alias"), if (e.alias.isNotBlank()) p.textPrimary else p.textMuted, cb.editAlias)
            CxTextAction(tr("groups.filter_btn"), if (e.groupId != null) p.blue else p.textMuted, cb.editGroup)
            if (editable) CxTextAction(tr("preview.edit"), p.textMuted, cb.editContent)
            CxTextAction(tr("preview.delete"), p.textMuted, cb.delete, Modifier.testTag("act-delete"))
        }
    }
    val right: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                isUrl -> CxSecondaryButton(tr("url.open_browser"), { cb.openUrl(text.trim()) })
                showPlain -> CxSecondaryButton(if (doneKey == "plain") tr("preview.copied") + " ✓" else tr("footer.paste_plain"), { cb.copy(true) })
            }
            CxSecondaryButton(if (doneKey == "copy") tr("preview.copied") + " ✓" else tr("preview.copy"), { cb.copy(false) }, Modifier.testTag("act-copy"))
            CxPrimaryButton(tr("footer.copy_return"), cb.copyAndReturn, Modifier.testTag("act-copy-return"))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 560.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { left() }
                right()
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                left()
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { right() }
            }
        }
    }
}

/** Code / JSON well with line-number gutter, lexical colors and (JSON) fold chevrons. */
@Composable
private fun CodeMain(
    e: ClipEntity,
    subtype: SmartSubtype,
    prep: Prepared,
    blocks: Map<Int, FoldBlock>,
    folded: Set<Int>,
    onFold: (Set<Int>) -> Unit,
) {
    val p = LocalCx.current
    val isJson = subtype == SmartSubtype.Json
    val rows = remember(prep, blocks, folded) { visibleFoldLines(prep.lines, blocks, folded) }
    val digits = prep.lines.size.toString().length
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { SelectionContainer {
            LazyColumn(
                Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(p.bgCode).testTag("code-well"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 9.dp),
            ) {
                items(rows, key = { it.number }) { line ->
                    Row {
                        // Line numbers stay out of a selection, matching the desktop gutter.
                        DisableSelection {
                            Text(
                                line.number.toString(),
                                fontFamily = MonoFont, fontSize = 11.sp, lineHeight = 18.sp, color = p.textMuted, textAlign = TextAlign.End,
                                modifier = Modifier.widthIn(min = (digits * 7 + 2).dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        if (blocks.isNotEmpty()) {
                            Box(Modifier.size(width = 14.dp, height = 18.dp), contentAlignment = Alignment.Center) {
                                val b = line.block
                                if (b != null) {
                                    Icon(
                                        if (line.folded) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                                        null,
                                        Modifier.size(14.dp).clickable { onFold(if (line.folded) folded - b.open else folded + b.open) },
                                        tint = p.textMuted,
                                    )
                                }
                            }
                            Spacer(Modifier.width(2.dp))
                        }
                        val styled = remember(line.text, p) { highlightCode(line.text, isJson, p) }
                        Text(styled, fontFamily = MonoFont, fontSize = 12.sp, lineHeight = 18.sp, color = p.textPrimary, modifier = Modifier.weight(1f))
                        val fb = line.block
                        if (line.folded && fb != null) {
                            val b: FoldBlock = fb
                            DisableSelection {
                                Text(
                                    tr(if (b.isObject) "preview.fold_keys" else "preview.fold_items", "count" to b.children),
                                    fontSize = 11.sp, lineHeight = 18.sp, color = p.textMuted, modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        } }
        Spacer(Modifier.height(7.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            CxChip(
                if (isJson) "JSON · UTF-8" else (e.detectedLang ?: "code").uppercase(),
                bg = if (isJson) p.greenSoft else p.purpleSoft,
                fg = if (isJson) p.green else p.purple,
                mono = true, bold = true,
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (isJson) tr("preview.json_hint", "chars" to prep.chars) else tr("preview.code_hint", "lines" to prep.lines.size, "chars" to prep.chars),
                fontSize = 12.sp, color = p.textMuted,
            )
        }
    }
}

/** Image preview, size meta and the OCR well (desktop `render_image_main`). */
@Composable
private fun ImageMain(e: ClipEntity, meta: JSONObject, actualSize: Boolean, doneKey: String?, cb: DetailCallbacks) {
    val p = LocalCx.current
    var scale by remember(e.id) { mutableFloatStateOf(1f) }
    var offset by remember(e.id) { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offset = if (scale == 1f && !actualSize) Offset.Zero else offset + pan
    }
    val ocr = e.ocrText.trim()
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.bgCode).transformable(state)
                .pointerInput(e.id) { detectTapGestures(onLongPress = { cb.saveImage() }) }.testTag("image-well"),
            contentAlignment = Alignment.Center,
        ) {
            BlobImage(
                e.blobRef,
                Modifier.fillMaxSize().padding(8.dp).clip(RoundedCornerShape(7.dp))
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                maxEdge = 2048,
                contentScale = if (actualSize) ContentScale.None else ContentScale.Fit,
            )
        }
        Spacer(Modifier.height(6.dp))
        val w = meta.optInt("width"); val h = meta.optInt("height")
        val fmt = meta.optString("format").ifEmpty { "PNG" }
        Text(
            if (w > 0) "$fmt $w × $h · ${HistoryRepository.formatBytes(e.byteSize)}" else "$fmt · ${HistoryRepository.formatBytes(e.byteSize)}",
            fontSize = 12.sp, color = p.textMuted, modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        if (ocr.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).clip(RoundedCornerShape(10.dp)).background(p.bgCode).padding(horizontal = 12.dp, vertical = 9.dp).testTag("ocr-well")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CxChip("OCR · " + tr("preview.ocr_done_tag"), bg = p.purpleSoft, fg = p.purple, bold = true)
                    Spacer(Modifier.width(6.dp))
                    Text(tr("preview.ocr_char_count", "count" to ocr.length), fontSize = 11.sp, color = p.textMuted, modifier = Modifier.weight(1f))
                    CxChip(if (doneKey == "ocr") tr("preview.copied") else tr("preview.ocr_copy"), onClick = { cb.copySnippet("ocr", ocr) }, done = doneKey == "ocr")
                }
                Spacer(Modifier.height(6.dp))
                SelectionContainer {
                    Text(ocr, fontSize = 13.sp, lineHeight = 19.sp, color = p.textPrimary, modifier = Modifier.verticalScroll(rememberScrollState()))
                }
            }
        }
    }
}

/** Monospace or plain text well on bg/code. */
@Composable
private fun Well(text: String, mono: Boolean = false, maxHeight: Int? = null) {
    val p = LocalCx.current
    SelectionContainer {
        Text(
            text,
            fontFamily = if (mono) MonoFont else null,
            fontSize = if (mono) 12.sp else 14.sp,
            lineHeight = if (mono) 18.sp else 21.sp,
            color = p.textPrimary,
            modifier = Modifier.fillMaxWidth().let { if (maxHeight != null) it.heightIn(max = maxHeight.dp) else it }
                .clip(RoundedCornerShape(10.dp)).background(p.bgCode)
                .let { if (maxHeight != null) it.verticalScroll(rememberScrollState()) else it }
                .padding(12.dp),
        )
    }
}

@Composable
private fun WellLabel(text: String) {
    Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = LocalCx.current.textSecondary, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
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

@Composable
private fun CopyRow(key: String, value: String, doneKey: String?, cb: DetailCallbacks, keyWidth: Int = 96) {
    val p = LocalCx.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { cb.copySnippet("kv-$key-$value", value) }.padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (key.isNotEmpty()) Text(key, fontSize = 12.sp, color = p.textMuted, modifier = Modifier.width(keyWidth.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontFamily = MonoFont, fontSize = 12.sp, color = p.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (doneKey == "kv-$key-$value") Text("✓", color = p.green, fontSize = 12.sp)
    }
}

@Composable
private fun TextMain(subtype: SmartSubtype, text: String, colorHex: String?, doneKey: String?, cb: DetailCallbacks) {
    val p = LocalCx.current
    when (subtype) {
        SmartSubtype.Color -> {
            val hex = colorHex ?: Inspector.parseHexColorNormalized(text)
            val color = hex?.let { parseColor(it) }
            if (color != null && hex != null) {
                Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(10.dp)).background(color))
                Spacer(Modifier.height(8.dp))
                Text(hex.uppercase(), fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, color = p.textPrimary)
                Spacer(Modifier.height(4.dp))
                val v = hex.removePrefix("#").take(6).toLong(16)
                val r = (v shr 16) and 0xFF; val g = (v shr 8) and 0xFF; val b = v and 0xFF
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.bgCode).padding(4.dp)) {
                    CopyRow("HEX", hex, doneKey, cb, 56)
                    CopyRow("RGB", "rgb($r, $g, $b)", doneKey, cb, 56)
                    if (text.trim() != hex) CopyRow(tr("preview.source"), text.trim(), doneKey, cb, 56)
                }
            } else Well(text)
        }
        SmartSubtype.Url -> {
            val url = text.trim()
            Well(url, mono = true)
            val params = remember(url) { runCatching { Uri.parse(url).let { u -> u.queryParameterNames.map { it to (u.getQueryParameter(it) ?: "") } } }.getOrDefault(emptyList()) }
            if (params.isNotEmpty()) {
                WellLabel(tr("preview.url_params_title"))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.bgCode).padding(4.dp)) {
                    for ((k, v) in params) CopyRow(k, v, doneKey, cb, 110)
                }
            }
        }
        SmartSubtype.Timestamp -> {
            val v = text.trim().toLongOrNull() ?: 0L
            val ms = if (text.trim().length == 10) v * 1000 else v
            Well(text.trim(), mono = true)
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.bgCode).padding(4.dp)) {
                CopyRow(tr("preview.local_time"), formatInstant(ms), doneKey, cb)
                CopyRow(tr("preview.utc_time"), formatInstant(ms, utc = true), doneKey, cb)
                CopyRow("", relativeTime(ms), doneKey, cb)
            }
        }
        SmartSubtype.Jwt -> {
            val parts = text.trim().split('.')
            val header = decodeBase64Url(parts.getOrElse(0) { "" })
            val payload = decodeBase64Url(parts.getOrElse(1) { "" })
            val exp = payload?.let { runCatching { JSONObject(it).optLong("exp", 0L) }.getOrNull() } ?: 0L
            if (exp > 0) {
                val expired = exp * 1000 < System.currentTimeMillis()
                CxChip(
                    tr(if (expired) "preview.jwt_expired" else "preview.jwt_valid") + " · exp " + formatInstant(exp * 1000),
                    bg = if (expired) p.red.copy(alpha = 0.12f) else p.greenSoft, fg = if (expired) p.red else p.green,
                )
            }
            WellLabel(tr("preview.jwt_header"))
            Well(header?.let { prettyJson(it) ?: it } ?: "?", mono = true, maxHeight = 200)
            WellLabel(tr("preview.jwt_payload"))
            val pp = payload?.let { prettyJson(it) ?: it } ?: "?"
            Well(pp, mono = true)
            Spacer(Modifier.height(8.dp))
            CxChip(if (doneKey == "jwt") tr("preview.copied") else tr("preview.copy_decoded"), onClick = { cb.copySnippet("jwt", pp) }, done = doneKey == "jwt")
        }
        SmartSubtype.Base64 -> {
            Well(text, mono = true, maxHeight = 160)
            val decoded = remember(text) {
                val body = Inspector.parseDataImageUri(text.trim())?.second ?: text.trim()
                Inspector.decodeStandardB64(body.take(64 * 1024))?.let { b ->
                    runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrNull()
                }
            }
            if (decoded != null) {
                WellLabel(tr("preview.decoded"))
                Well(decoded, mono = true, maxHeight = 240)
                Spacer(Modifier.height(8.dp))
                CxChip(if (doneKey == "b64") tr("preview.copied") else tr("preview.copy_decoded"), onClick = { cb.copySnippet("b64", decoded) }, done = doneKey == "b64")
            }
        }
        SmartSubtype.Json, SmartSubtype.Code, SmartSubtype.Plain -> Well(text)
    }
}

@Composable
private fun FilesMain(e: ClipEntity) {
    val paths = remember(e.payloadInline) {
        runCatching { org.json.JSONArray(e.payloadInline ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
    }
    val p = LocalCx.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.bgCode).padding(6.dp)) {
        for (path in paths) {
            Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CxIcon(AppIcon.File, 15.dp, p.textMuted)
                Spacer(Modifier.width(8.dp))
                SelectionContainer { Text(path, fontFamily = MonoFont, fontSize = 12.sp, color = p.textPrimary) }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(tr("preview.files_note"), fontSize = 12.sp, color = p.textMuted)
}

@Composable
private fun RichMain(e: ClipEntity, plain: String) {
    val html = remember(e.payloadInline) { runCatching { JSONObject(e.payloadInline ?: "{}").optString("html") }.getOrNull().orEmpty() }
    Well(plain)
    if (html.isNotEmpty()) {
        WellLabel(tr("preview.html"))
        Well(html, mono = true, maxHeight = 240)
    }
}

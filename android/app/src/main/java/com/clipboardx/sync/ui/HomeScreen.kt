package com.clipboardx.sync.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clipboardx.core.ClipKind
import com.clipboardx.core.ClipSummary
import com.clipboardx.core.FilterTab
import com.clipboardx.core.PinMove
import com.clipboardx.core.SearchCandidate
import com.clipboardx.sync.App
import com.clipboardx.sync.Capture
import com.clipboardx.sync.ClipActions
import com.clipboardx.sync.I18n
import com.clipboardx.sync.SyncRepository
import com.clipboardx.sync.SyncStatus
import com.clipboardx.sync.data.GroupEntity
import com.clipboardx.sync.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    onOpenDetail: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onUnlockVault: () -> Unit,
    compact: Boolean = false,
    onCopied: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = App.prefs
    var tab by rememberSaveable { mutableStateOf(FilterTab.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var groupId by rememberSaveable { mutableStateOf<Long?>(null) }
    val rows by App.history.candidates.collectAsState(initial = emptyList<SearchCandidate>())
    val groups by App.history.groups.collectAsState(initial = emptyList())
    var results by remember { mutableStateOf<List<ClipSummary>>(emptyList()) }
    val selection = remember { mutableStateListOf<Long>() }
    var sheetFor by remember { mutableStateOf<ClipSummary?>(null) }
    var aliasFor by remember { mutableStateOf<ClipSummary?>(null) }
    var groupFor by remember { mutableStateOf<ClipSummary?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val syncStatus by SyncRepository.status.collectAsState()
    val prefsVersion by prefs.version.collectAsState()
    val paired = remember(prefsVersion) { prefs.isPaired }

    LaunchedEffect(rows, tab, query, groupId) {
        results = withContext(Dispatchers.Default) { App.history.query(rows, tab, groupId, query) }
    }

    fun copy(s: ClipSummary, plain: Boolean = false) {
        scope.launch {
            if (ClipActions.copyById(context, s.id, plain)) {
                App.toast(I18n.t("preview.copied"))
                onCopied()
            }
        }
    }

    Scaffold(
        topBar = {
            if (selection.isNotEmpty()) {
                TopAppBar(
                    title = { Text(tr("topbar.selected", "count" to selection.size)) },
                    navigationIcon = { IconButton(onClick = { selection.clear() }) { Icon(Icons.Default.Close, null) } },
                    actions = {
                        IconButton(onClick = { selection.clear(); selection.addAll(results.map { it.id }) }) {
                            Icon(Icons.Default.SelectAll, tr("topbar.select_all"))
                        }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, tr("preview.delete")) }
                    },
                )
            } else if (!compact) {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("app.name"))
                            if (paired) {
                                Spacer(Modifier.width(8.dp))
                                val c = when (syncStatus) {
                                    SyncStatus.Connected -> LocalExtraColors.current.green
                                    SyncStatus.Connecting -> LocalExtraColors.current.amber
                                    else -> MaterialTheme.colorScheme.error
                                }
                                Box(Modifier.size(8.dp).clip(CircleShape).background(c))
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    actions = {
                        IconButton(onClick = {
                            scope.launch {
                                val o = Capture.captureClipboard(context, null, send = prefs.autoSendOnOpen, onlyIfNew = true)
                                App.toast(Capture.describe(o))
                            }
                        }) { Icon(Icons.Default.ContentPaste, tr("topbar.capture")) }
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, tr("topbar.settings")) }
                    },
                )
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                placeholder = { Text(tr("search.placeholder")) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, null) } },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The overlay panel has no activity window, so it skips dialogs (vault, groups, sheets).
                for (t in FilterTab.ALL_FULL) {
                    if (compact && t == FilterTab.Accounts) continue
                    FilterChip(selected = tab == t, onClick = { tab = t; selection.clear() }, label = { Text(tr(t.i18nKey)) })
                }
                if (tab != FilterTab.Accounts && !compact) GroupFilter(groups, groupId) { groupId = it }
            }
            if (tab == FilterTab.Accounts) {
                VaultPane(query = query, onUnlock = onUnlockVault)
                return@Column
            }
            if (results.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(48.dp))
                    Text(tr("search.empty_title"), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(tr("search.empty_hint"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text(tr("search.syntax_hint"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            } else {
                Text(
                    tr("search.count_items", "count" to results.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(start = 16.dp, top = 2.dp),
                )
                LazyColumn(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    items(results, key = { it.id }) { s ->
                        val selected = s.id in selection
                        ClipRow(
                            s = s,
                            query = query,
                            selected = selected,
                            selecting = selection.isNotEmpty(),
                            onClick = {
                                when {
                                    selection.isNotEmpty() -> if (selected) selection.remove(s.id) else selection.add(s.id)
                                    prefs.tapToCopy || compact -> copy(s)
                                    else -> onOpenDetail(s.id)
                                }
                            },
                            onLongClick = {
                                when {
                                    compact -> copy(s, plain = true)
                                    selection.isEmpty() -> sheetFor = s
                                    else -> selection.add(s.id)
                                }
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }

    sheetFor?.let { s ->
        ModalBottomSheet(onDismissRequest = { sheetFor = null }) {
            val pinnedHere = s.pinOrder != null
            fun act(block: suspend () -> Unit) {
                sheetFor = null
                scope.launch { block() }
            }
            Text(s.alias.ifEmpty { s.previewText }, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            SheetItem(tr("context_menu.detail")) { sheetFor = null; onOpenDetail(s.id) }
            SheetItem(tr("context_menu.copy_only")) { sheetFor = null; copy(s) }
            if (s.kind == ClipKind.RichText || s.kind == ClipKind.Files) SheetItem(tr("context_menu.paste_plain")) { sheetFor = null; copy(s, plain = true) }
            SheetItem(tr(if (s.isFavorite) "context_menu.unfavorite" else "context_menu.favorite")) { act { App.history.toggleFavorite(s.id) } }
            if (pinnedHere) {
                SheetItem(tr("context_menu.unpin")) { act { App.history.unpin(s.id) } }
                SheetItem(tr("context_menu.pin_move_up")) { act { App.history.movePin(s.id, PinMove.Up, tabForPin(tab, query)) } }
                SheetItem(tr("context_menu.pin_move_down")) { act { App.history.movePin(s.id, PinMove.Down, tabForPin(tab, query)) } }
                SheetItem(tr("context_menu.pin_move_top")) { act { App.history.movePin(s.id, PinMove.Top, tabForPin(tab, query)) } }
            } else {
                SheetItem(tr("context_menu.pin")) { act { App.history.pin(s.id, tabForPin(tab, query)) } }
            }
            SheetItem(tr("context_menu.edit_alias")) { sheetFor = null; aliasFor = s }
            SheetItem(tr("context_menu.assign_group")) { sheetFor = null; groupFor = s }
            if (prefs.isPaired && s.kind != ClipKind.Files) {
                SheetItem(tr("context_menu.send")) {
                    act {
                        val e = App.history.get(s.id) ?: return@act
                        val p = App.history.payloadOf(e, false) ?: return@act
                        val r = SyncRepository.send(p, recordInHistory = false)
                        App.toast(r.fold({ I18n.t("toast.sent") }, { I18n.t("toast.send_failed", "msg" to it.message) }))
                    }
                }
            }
            SheetItem(tr("context_menu.select")) { sheetFor = null; selection.add(s.id) }
            SheetItem(tr("context_menu.delete"), danger = true) { act { App.history.delete(listOf(s.id)) } }
            Spacer(Modifier.height(24.dp))
        }
    }

    aliasFor?.let { s ->
        TextPromptDialog(tr("context_menu.edit_alias"), s.alias, tr("preview.alias_placeholder"), onDismiss = { aliasFor = null }) { v ->
            aliasFor = null
            scope.launch { App.history.setAlias(s.id, v) }
        }
    }

    groupFor?.let { s ->
        GroupPickerDialog(groups, s.groupId, onDismiss = { groupFor = null }) { gid ->
            groupFor = null
            scope.launch { App.history.assignGroup(s.id, gid) }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("vault.confirm_delete")) },
            text = { Text(tr("topbar.selected", "count" to selection.size)) },
            confirmButton = {
                TextButton(onClick = {
                    val ids = selection.toList()
                    confirmDelete = false
                    selection.clear()
                    scope.launch {
                        App.history.delete(ids)
                        App.toast(I18n.t("toast.deleted", "count" to ids.size))
                    }
                }) { Text(tr("preview.delete")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("common.cancel")) } },
        )
    }
}

/** Pins belong to the tab they were made in (desktop `pin_item_in`), honouring a `type:` prefix. */
private fun tabForPin(tab: FilterTab, query: String): FilterTab =
    com.clipboardx.core.Search.effectiveTab(tab, com.clipboardx.core.Search.parseQuery(query))

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipRow(
    s: ClipSummary,
    query: String,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val colorHex = remember(s.metaJson) { runCatching { JSONObject(s.metaJson).optString("color_hex").takeIf { it.startsWith("#") } }.getOrNull() }
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) cs.secondaryContainer else cs.surfaceContainerLow)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Checkbox(checked = selected, onCheckedChange = { onClick() })
        }
        if (s.kind == ClipKind.Image) {
            BlobImage(s.thumbRef, Modifier.size(width = 72.dp, height = 54.dp).clip(RoundedCornerShape(6.dp)), maxEdge = 240)
        } else {
            TypeBadge(s.kind, s.subtype, colorHex)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (s.alias.isNotEmpty()) {
                Text(highlighted(s.alias, query, cs.primaryContainer), style = MaterialTheme.typography.labelLarge, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val main = s.matchSnippet ?: s.previewText
            Text(
                highlighted(main, query, cs.primaryContainer),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(s.sourceAppName, relativeTime(s.updatedAtMs), s.detectedLang).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelSmall, color = cs.outline, maxLines = 1)
        }
        if (s.pinOrder != null) Icon(Icons.Default.PushPin, null, Modifier.size(16.dp), tint = cs.primary)
        if (s.isFavorite) Icon(Icons.Default.Star, null, Modifier.size(16.dp), tint = LocalExtraColors.current.amber)
    }
}

@Composable
private fun SheetItem(text: String, danger: Boolean = false, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(text, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
        modifier = Modifier.combinedClickableCompat(onClick),
    )
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.then(Modifier.combinedClickable(onClick = onClick))

@Composable
private fun GroupFilter(groups: List<GroupEntity>, groupId: Long?, onSelect: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        val name = groups.firstOrNull { it.id == groupId }?.name
        FilterChip(selected = groupId != null, onClick = { open = true }, label = { Text((name ?: tr("groups.filter_btn")) + " ▾") })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(tr("groups.all")) }, onClick = { onSelect(null); open = false })
            for (g in groups) DropdownMenuItem(text = { Text(g.name) }, onClick = { onSelect(g.id); open = false })
            HorizontalDivider()
            DropdownMenuItem(text = { Text(tr("groups.new_btn")) }, onClick = { open = false; create = true })
            if (groupId != null) {
                DropdownMenuItem(text = { Text(tr("groups.delete"), color = MaterialTheme.colorScheme.error) }, onClick = {
                    open = false
                    val id = groupId
                    onSelect(null)
                    scope.launch { App.history.deleteGroup(id) }
                })
            }
        }
    }
    if (create) {
        TextPromptDialog(tr("groups.create_prompt"), "", tr("groups.create_prompt"), onDismiss = { create = false }) { v ->
            create = false
            if (v.isNotBlank()) scope.launch { onSelect(App.history.createGroup(v)) }
        }
    }
}

@Composable
fun TextPromptDialog(title: String, initial: String, placeholder: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, placeholder = { Text(placeholder) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onConfirm(v) }) { Text(tr("common.ok")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("common.cancel")) } },
    )
}

@Composable
fun GroupPickerDialog(groups: List<GroupEntity>, current: Long?, onDismiss: () -> Unit, onPick: (Long?) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("context_menu.assign_group")) },
        text = {
            Column {
                ListItem(headlineContent = { Text(tr("groups.ungrouped")) }, modifier = Modifier.combinedClickableCompat { onPick(null) },
                    trailingContent = { if (current == null) Icon(Icons.Default.Star, null) })
                for (g in groups) {
                    ListItem(headlineContent = { Text(g.name) }, modifier = Modifier.combinedClickableCompat { onPick(g.id) },
                        trailingContent = { if (current == g.id) Icon(Icons.Default.Star, null) })
                }
                if (groups.isEmpty()) Text(tr("groups.empty"), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { creating = true }) { Text(tr("groups.new_btn")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("common.cancel")) } },
    )
    if (creating) {
        TextPromptDialog(tr("groups.create_prompt"), "", tr("groups.create_prompt"), onDismiss = { creating = false }) { v ->
            creating = false
            if (v.isNotBlank()) scope.launch { onPick(App.history.createGroup(v)) }
        }
    }
}

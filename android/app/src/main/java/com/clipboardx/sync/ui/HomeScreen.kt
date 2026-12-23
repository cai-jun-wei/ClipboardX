package com.clipboardx.sync.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clipboardx.core.ClipKind
import com.clipboardx.core.ClipSummary
import com.clipboardx.core.FilterTab
import com.clipboardx.core.NewItemsTracker
import com.clipboardx.core.PinMove
import com.clipboardx.core.SearchCandidate
import com.clipboardx.core.SmartSubtype
import com.clipboardx.sync.App
import com.clipboardx.sync.Capture
import com.clipboardx.sync.ClipActions
import com.clipboardx.sync.I18n
import com.clipboardx.sync.SyncRepository
import com.clipboardx.sync.SyncStatus
import com.clipboardx.sync.data.GroupEntity
import com.clipboardx.sync.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One entry of the long-press menu (desktop right-click `render_context_menu_overlay`). */
enum class RowMenuAction {
    Detail, Copy, CopyAndReturn, CopyPlain, CopyOcr, SaveImage, Pin, Unpin, PinUp, PinDown, PinTop, Favorite, Unfavorite,
    EditAlias, AssignGroup, EditContent, Send, Select, Delete,
}

/** Menu entries for one row, in the desktop order (paste → copy on Android). */
fun rowMenuActions(s: ClipSummary, compact: Boolean, paired: Boolean): List<RowMenuAction> = buildList {
    // Single tap copies by default on phones, so the menu is the way into the preview card.
    if (!compact) add(RowMenuAction.Detail)
    add(RowMenuAction.Copy)
    if (!compact) add(RowMenuAction.CopyAndReturn)
    if (s.kind == ClipKind.RichText || s.kind == ClipKind.Files || s.subtype == SmartSubtype.Json || s.subtype == SmartSubtype.Code) add(RowMenuAction.CopyPlain)
    if (s.kind == ClipKind.Image && s.ocrText.isNotBlank()) add(RowMenuAction.CopyOcr)
    if (s.kind == ClipKind.Image) add(RowMenuAction.SaveImage)
    if (s.pinOrder != null) {
        add(RowMenuAction.Unpin); add(RowMenuAction.PinUp); add(RowMenuAction.PinDown); add(RowMenuAction.PinTop)
    } else add(RowMenuAction.Pin)
    add(if (s.isFavorite) RowMenuAction.Unfavorite else RowMenuAction.Favorite)
    add(RowMenuAction.EditAlias)
    add(RowMenuAction.AssignGroup)
    if (s.kind == ClipKind.Text || s.kind == ClipKind.RichText) add(RowMenuAction.EditContent)
    if (paired && s.kind != ClipKind.Files) add(RowMenuAction.Send)
    add(RowMenuAction.Select)
    add(RowMenuAction.Delete)
}

private val RowMenuAction.i18nKey: String
    get() = when (this) {
        RowMenuAction.Detail -> "context_menu.detail"
        RowMenuAction.Copy -> "context_menu.copy_only"
        RowMenuAction.CopyAndReturn -> "context_menu.copy_return"
        RowMenuAction.CopyPlain -> "context_menu.copy_plain"
        RowMenuAction.CopyOcr -> "context_menu.copy_ocr"
        RowMenuAction.SaveImage -> "context_menu.save_image"
        RowMenuAction.Pin -> "context_menu.pin"
        RowMenuAction.Unpin -> "context_menu.unpin"
        RowMenuAction.PinUp -> "context_menu.pin_move_up"
        RowMenuAction.PinDown -> "context_menu.pin_move_down"
        RowMenuAction.PinTop -> "context_menu.pin_move_top"
        RowMenuAction.Favorite -> "context_menu.favorite"
        RowMenuAction.Unfavorite -> "context_menu.unfavorite"
        RowMenuAction.EditAlias -> "context_menu.edit_alias"
        RowMenuAction.AssignGroup -> "context_menu.assign_group"
        RowMenuAction.EditContent -> "context_menu.edit_content"
        RowMenuAction.Send -> "context_menu.send"
        RowMenuAction.Select -> "context_menu.select"
        RowMenuAction.Delete -> "context_menu.delete"
    }

@Composable
fun HomeScreen(
    onOpenDetail: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onUnlockVault: () -> Unit,
    compact: Boolean = false,
    onCopied: () -> Unit = {},
    onCopyAndReturn: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = App.prefs
    var tab by rememberSaveable { mutableStateOf(FilterTab.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var groupId by rememberSaveable { mutableStateOf<Long?>(null) }
    var activeId by rememberSaveable { mutableStateOf<Long?>(null) }
    val rows by App.history.candidates.collectAsState(initial = emptyList<SearchCandidate>())
    val groups by App.history.groups.collectAsState(initial = emptyList())
    val total by App.history.count.collectAsState(initial = 0)
    var results by remember { mutableStateOf<List<ClipSummary>>(emptyList()) }
    val selection = remember { mutableStateListOf<Long>() }
    var aliasFor by remember { mutableStateOf<ClipSummary?>(null) }
    var groupFor by remember { mutableStateOf<ClipSummary?>(null) }
    var editFor by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val syncStatus by SyncRepository.status.collectAsState()
    val prefsVersion by prefs.version.collectAsState()
    val paired = remember(prefsVersion) { prefs.isPaired }
    val tapToCopy = remember(prefsVersion) { prefs.tapToCopy }

    // New-items handling: Compose keeps the first visible key anchored when rows are added above
    // it, so new clips stay off-screen. Pin to the top when the user was there; otherwise show
    // the 「↑ N 条新内容」 pill. The tracker resets when the tab, search or group changes.
    val listState = rememberLazyListState()
    val tracker = remember { NewItemsTracker() }
    var newCount by remember { mutableStateOf(0) }
    fun listAtTop() = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= AT_TOP_SLOP_PX

    LaunchedEffect(rows, tab, query, groupId) {
        val next = withContext(Dispatchers.Default) { App.history.query(rows, tab, groupId, query) }
        // Read the position before the new rows are laid out (afterwards the anchor has moved).
        val atTop = listAtTop()
        val decision = tracker.onList(Triple(tab, query, groupId), next, atTop, App.history::isLocalWrite)
        if (decision == NewItemsTracker.Decision.ScrollToTop && atTop) listState.requestScrollToItem(0)
        results = next
        when (decision) {
            NewItemsTracker.Decision.ScrollToTop -> {
                newCount = 0
                if (!atTop) listState.animateScrollToItem(0)
            }
            is NewItemsTracker.Decision.ShowPill -> newCount = decision.count
            NewItemsTracker.Decision.None -> newCount = tracker.pendingCount
        }
    }
    // Scrolling back to the top by hand counts as having seen the new clips.
    LaunchedEffect(listState) {
        snapshotFlow { listAtTop() }.distinctUntilChanged().collect { top ->
            if (top && tracker.pendingCount > 0) {
                tracker.markAllSeen(results)
                newCount = 0
            }
        }
    }

    fun copy(s: ClipSummary, plain: Boolean = false, andReturn: Boolean = false) {
        scope.launch {
            if (ClipActions.copyById(context, s.id, plain)) {
                App.toast(I18n.t("preview.copied"))
                onCopied()
                if (andReturn) onCopyAndReturn()
            }
        }
    }

    fun onMenu(s: ClipSummary, a: RowMenuAction) {
        val pinTab = tabForPin(tab, query)
        when (a) {
            RowMenuAction.Detail -> onOpenDetail(s.id)
            RowMenuAction.Copy -> copy(s)
            RowMenuAction.CopyAndReturn -> copy(s, andReturn = true)
            RowMenuAction.CopyPlain -> copy(s, plain = true)
            RowMenuAction.CopyOcr -> { ClipActions.copyText(context, s.ocrText); App.toast(I18n.t("preview.copied")) }
            RowMenuAction.SaveImage -> scope.launch {
                val e = App.history.get(s.id) ?: return@launch
                App.toast(I18n.t(if (ClipActions.saveImage(context, e)) "toast.image_saved" else "toast.image_save_failed"))
            }
            RowMenuAction.Pin -> scope.launch { App.history.pin(s.id, pinTab) }
            RowMenuAction.Unpin -> scope.launch { App.history.unpin(s.id) }
            RowMenuAction.PinUp -> scope.launch { App.history.movePin(s.id, PinMove.Up, pinTab) }
            RowMenuAction.PinDown -> scope.launch { App.history.movePin(s.id, PinMove.Down, pinTab) }
            RowMenuAction.PinTop -> scope.launch { App.history.movePin(s.id, PinMove.Top, pinTab) }
            RowMenuAction.Favorite, RowMenuAction.Unfavorite -> scope.launch { App.history.toggleFavorite(s.id) }
            RowMenuAction.EditAlias -> aliasFor = s
            RowMenuAction.AssignGroup -> groupFor = s
            RowMenuAction.EditContent -> scope.launch {
                editFor = withContext(Dispatchers.IO) { App.history.get(s.id)?.let { App.history.fullText(it) } }
            }
            RowMenuAction.Send -> scope.launch {
                val e = App.history.get(s.id) ?: return@launch
                val p = App.history.payloadOf(e, false) ?: return@launch
                val r = SyncRepository.send(p, recordInHistory = false)
                App.toast(r.fold({ I18n.t("toast.sent") }, { I18n.t("toast.send_failed", "msg" to it.message) }))
            }
            RowMenuAction.Select -> selection.add(s.id)
            RowMenuAction.Delete -> scope.launch { App.history.delete(listOf(s.id)) }
        }
    }

    val p = LocalCx.current
    val (statusText, statusColor) = when {
        !paired -> tr("footer.encrypted_local") to p.green
        syncStatus == SyncStatus.Connected -> tr("settings.sync.status_connected") to p.green
        syncStatus == SyncStatus.Connecting -> tr("settings.sync.status_connecting") to p.amber
        else -> tr("settings.sync.status_error") to p.red
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(p.bgWindow).let { if (compact) it else it.windowInsetsPadding(WindowInsets.safeDrawing) },
    ) {
        val wide = !compact && maxWidth >= 720.dp
        val hint = when {
            tab == FilterTab.Accounts -> tr("footer.phone_vault_hint")
            compact || tapToCopy -> tr("footer.phone_copy_hint")
            wide -> tr("footer.phone_pane_hint")
            else -> tr("footer.phone_hint")
        }
        val active = if (wide) activeId?.takeIf { id -> results.any { it.id == id } } ?: results.firstOrNull()?.id else null
        HomeLayout(
            query = query,
            onQuery = { query = it },
            tab = tab,
            onTab = { tab = it; selection.clear() },
            tabs = if (compact) FilterTab.ALL_FULL - FilterTab.Accounts else FilterTab.ALL_FULL,
            countLabel = if (tab == FilterTab.Accounts) null else tr("search.count_items", "count" to if (query.isBlank() && groupId == null && tab == FilterTab.All) total else results.size),
            groupSlot = if (tab != FilterTab.Accounts && !compact) ({ GroupFilter(groups, groupId) { groupId = it } }) else null,
            topActions = if (compact) null else ({
                CxIconButton(
                    AppIcon.Plus,
                    onClick = {
                        scope.launch {
                            val o = Capture.captureClipboard(context, null, send = prefs.autoSendOnOpen, onlyIfNew = true)
                            App.toast(Capture.describe(o))
                        }
                    },
                    tint = p.blue,
                    bg = p.blueSoft,
                    contentDescription = tr("topbar.capture"),
                )
                CxIconButton(AppIcon.Settings, onClick = onOpenSettings, contentDescription = tr("topbar.settings"), modifier = Modifier.testTag("open-settings"))
            }),
            selectionCount = selection.size,
            onSelectAll = { selection.clear(); selection.addAll(results.map { it.id }) },
            onDeleteSelected = { confirmDelete = true },
            onClearSelection = { selection.clear() },
            footerHint = hint,
            footerStatus = statusText,
            footerColor = statusColor,
            wide = wide,
            detail = if (wide && tab != FilterTab.Accounts) ({
                val id = active
                if (id == null) DetailIdle(Modifier.fillMaxSize())
                else DetailPane(id, onBack = null, onCopyAndReturn = onCopyAndReturn, onDeleted = { activeId = null }, modifier = Modifier.fillMaxSize())
            }) else null,
        ) {
            if (tab == FilterTab.Accounts) {
                VaultPane(query = query, onUnlock = onUnlockVault)
            } else if (results.isEmpty()) {
                DetailIdle(Modifier.fillMaxSize(), tr("search.empty_title"), tr("search.empty_hint") + "\n\n" + tr("search.syntax_hint"))
            } else {
                val groupNames = remember(groups) { groups.associate { it.id to it.name } }
                Box(Modifier.fillMaxSize()) {
                    ClipList(
                        state = listState,
                        results = results,
                        query = query,
                        activeId = active,
                        selection = selection,
                        groupNames = groupNames,
                        compact = compact,
                        paired = paired,
                        onClick = { s ->
                            when {
                                selection.isNotEmpty() -> if (s.id in selection) selection.remove(s.id) else selection.add(s.id)
                                tapToCopy || compact -> copy(s)
                                wide -> activeId = s.id
                                else -> onOpenDetail(s.id)
                            }
                        },
                        onLongClickCompact = { s -> if (s.kind == ClipKind.Image) onMenu(s, RowMenuAction.SaveImage) else copy(s, plain = true) },
                        onMenu = { s, a ->
                            if (a == RowMenuAction.Detail && wide) {
                                activeId = s.id
                            } else {
                                onMenu(s, a)
                            }
                        },
                    )
                    NewItemsPill(
                        count = newCount,
                        onClick = {
                            tracker.markAllSeen(results)
                            newCount = 0
                            scope.launch { listState.animateScrollToItem(0) }
                        },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                    )
                }
            }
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
    editFor?.let { t -> EditContentDialog(t, onDismiss = { editFor = null }) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = p.bgSurface,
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
                }) { Text(tr("preview.delete"), color = p.red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("common.cancel")) } },
        )
    }
}

/**
 * Stateless chrome of the main panel (desktop dual / slim layout): topbar search + icons, filter
 * strip with 分组 ▾ and the count, the list (and on wide screens the preview card), and the footer.
 */
@Composable
fun HomeLayout(
    query: String,
    onQuery: (String) -> Unit,
    tab: FilterTab,
    onTab: (FilterTab) -> Unit,
    tabs: List<FilterTab>,
    countLabel: String?,
    groupSlot: (@Composable () -> Unit)?,
    topActions: (@Composable () -> Unit)?,
    selectionCount: Int,
    onSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
    onClearSelection: () -> Unit,
    footerHint: String,
    footerStatus: String,
    footerColor: Color,
    wide: Boolean,
    detail: (@Composable () -> Unit)?,
    list: @Composable () -> Unit,
) {
    val p = LocalCx.current
    Column(Modifier.fillMaxSize()) {
        // ---- topbar ----
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (selectionCount > 0) {
                CxIconButton(AppIcon.Close, onClick = onClearSelection)
                Text(tr("topbar.selected", "count" to selectionCount), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = p.textPrimary, modifier = Modifier.weight(1f))
                CxSecondaryButton(tr("topbar.select_all"), onSelectAll)
                CxSecondaryButton(tr("preview.delete"), onDeleteSelected, color = p.red)
            } else {
                CxSearchField(query, onQuery, tr("search.placeholder"), Modifier.weight(1f))
                topActions?.invoke()
            }
        }
        // ---- filter strip ----
        CxTabStrip(tabs, tab, onTab, Modifier.padding(start = 8.dp, end = 12.dp, top = 2.dp, bottom = 6.dp)) {
            if (groupSlot != null) {
                Spacer(Modifier.width(4.dp))
                groupSlot()
            }
            if (countLabel != null) {
                Spacer(Modifier.width(8.dp))
                Text(countLabel, fontSize = 12.sp, color = p.textMuted, maxLines = 1, modifier = Modifier.testTag("count"))
            }
        }
        // ---- body ----
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (wide && detail != null) {
                Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 10.dp, bottom = 4.dp)) {
                    Box(Modifier.width(340.dp).fillMaxHeight()) { list() }
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(p.bgSurface)) { detail() }
                }
            } else {
                list()
            }
        }
        CxFooter(footerHint, footerStatus, footerColor)
    }
}

@Composable
fun ClipList(
    state: LazyListState,
    results: List<ClipSummary>,
    query: String,
    activeId: Long?,
    selection: List<Long>,
    groupNames: Map<Long, String>,
    compact: Boolean,
    paired: Boolean,
    onClick: (ClipSummary) -> Unit,
    onLongClickCompact: (ClipSummary) -> Unit,
    onMenu: (ClipSummary, RowMenuAction) -> Unit,
) {
    var menuFor by remember { mutableStateOf<Long?>(null) }
    LazyColumn(Modifier.fillMaxSize().testTag("clip-list"), state = state, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
        itemsIndexed(results, key = { _, s -> s.id }) { ix, s ->
            Box(Modifier.animateItem()) {
                ClipRow(
                    s = s,
                    ix = ix,
                    query = query,
                    active = s.id == activeId || s.id in selection,
                    selecting = selection.isNotEmpty(),
                    checked = s.id in selection,
                    groupName = s.groupId?.let { groupNames[it] },
                    onClick = { onClick(s) },
                    onLongClick = {
                        when {
                            compact -> onLongClickCompact(s)
                            selection.isNotEmpty() -> onClick(s)
                            else -> menuFor = s.id
                        }
                    },
                )
                if (menuFor == s.id) {
                    RowContextMenu(s, compact, paired, onDismiss = { menuFor = null }) { a -> menuFor = null; onMenu(s, a) }
                }
            }
        }
    }
}

/** Within this many pixels of the first row still counts as "at the top" of the list. */
private const val AT_TOP_SLOP_PX = 24

/** Floating 「↑ N 条新内容」 pill over the top of the list; tapping it scrolls to the newest clip. */
@Composable
fun NewItemsPill(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalCx.current
    // Keep the last count on screen while the pill animates out.
    val last = remember { intArrayOf(0) }
    if (count > 0) last[0] = count
    val shown = last[0]
    AnimatedVisibility(
        visible = count > 0,
        modifier = modifier,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it },
    ) {
        Row(
            Modifier
                .shadow(6.dp, CircleShape)
                .clip(CircleShape)
                .background(p.blue)
                .clickable(onClickLabel = tr("home.new_items_jump"), onClick = onClick)
                .padding(start = 12.dp, end = 14.dp, top = 7.dp, bottom = 7.dp)
                .testTag("new-items-pill"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.ArrowUpward, null, Modifier.size(15.dp), tint = p.onPrimary)
            Spacer(Modifier.width(5.dp))
            Text(tr("home.new_items", "count" to shown), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.onPrimary, maxLines = 1)
        }
    }
}

/** Desktop context menu card: surface, radius 9, compact items with a glyph. */
@Composable
fun RowContextMenu(s: ClipSummary, compact: Boolean, paired: Boolean, onDismiss: () -> Unit, onPick: (RowMenuAction) -> Unit) {
    val p = LocalCx.current
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(10.dp),
        containerColor = p.bgSurface,
        shadowElevation = 10.dp,
        offset = androidx.compose.ui.unit.DpOffset(56.dp, 0.dp),
    ) {
        for (a in rowMenuActions(s, compact, paired)) {
            if (a == RowMenuAction.Delete) HorizontalDivider(Modifier.padding(vertical = 2.dp, horizontal = 8.dp), color = p.bgHover)
            val fg = if (a == RowMenuAction.Delete) p.red else p.textPrimary
            DropdownMenuItem(
                text = { Text(tr(a.i18nKey), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = fg) },
                leadingIcon = { MenuGlyph(a, fg) },
                onClick = { onPick(a) },
                modifier = Modifier.height(38.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            )
        }
    }
}

@Composable
private fun MenuGlyph(a: RowMenuAction, tint: Color) {
    when (a) {
        RowMenuAction.Detail -> CxIcon(AppIcon.Eye, 15.dp, tint)
        RowMenuAction.Copy, RowMenuAction.CopyPlain, RowMenuAction.CopyOcr -> CxIcon(AppIcon.Copy, 15.dp, tint)
        RowMenuAction.CopyAndReturn -> CxIcon(AppIcon.Bolt, 15.dp, tint)
        RowMenuAction.Pin, RowMenuAction.Unpin, RowMenuAction.PinUp, RowMenuAction.PinDown, RowMenuAction.PinTop ->
            Icon(Icons.Default.PushPin, null, Modifier.size(15.dp), tint = tint)
        RowMenuAction.Favorite, RowMenuAction.Unfavorite -> Icon(Icons.Default.Star, null, Modifier.size(15.dp), tint = tint)
        RowMenuAction.EditAlias, RowMenuAction.EditContent -> CxIcon(AppIcon.Text, 15.dp, tint)
        RowMenuAction.AssignGroup -> CxIcon(AppIcon.Clipboard, 15.dp, tint)
        RowMenuAction.Send -> CxIcon(AppIcon.Upload, 15.dp, tint)
        RowMenuAction.SaveImage -> Icon(Icons.Default.ArrowDownward, null, Modifier.size(15.dp), tint = tint)
        RowMenuAction.Select -> Icon(Icons.Default.Check, null, Modifier.size(15.dp), tint = tint)
        RowMenuAction.Delete -> CxIcon(AppIcon.Close, 15.dp, tint)
    }
}

/** Pins belong to the tab they were made in (desktop `pin_item_in`), honouring a `type:` prefix. */
private fun tabForPin(tab: FilterTab, query: String): FilterTab =
    com.clipboardx.core.Search.effectiveTab(tab, com.clipboardx.core.Search.parseQuery(query))

/** List row (desktop `render_clip_row`): glyph / thumb, one-line title, source subtitle, time + ^N. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipRow(
    s: ClipSummary,
    ix: Int,
    query: String,
    active: Boolean,
    selecting: Boolean,
    checked: Boolean,
    groupName: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalCx.current
    val colorHex = remember(s.metaJson) { runCatching { JSONObject(s.metaJson).optString("color_hex").takeIf { it.startsWith("#") } }.getOrNull() }
    val alias = s.alias.trim()
    val isColor = s.subtype == SmartSubtype.Color
    val mono = alias.isEmpty() && (isColor || s.subtype == SmartSubtype.Code || s.subtype == SmartSubtype.Json || s.subtype == SmartSubtype.Jwt)
    val source = s.sourceAppName ?: "System"
    val subtitle = when {
        s.matchSnippet != null -> "$source · ${s.matchSnippet}"
        groupName != null -> "$source · $groupName"
        s.kind == ClipKind.Image && s.ocrText.isNotBlank() -> "$source · ${tr("preview.ocr_done_tag")}"
        else -> source
    }
    val title = alias.ifEmpty { s.previewText.replace('\n', ' ') }
    Row(
        modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .height(CxSize.rowHeight)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) p.bgSelected else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp)
            .testTag("row-$ix"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Box(
                Modifier.size(20.dp).clip(CircleShape).background(if (checked) p.blue else p.bgElevated),
                contentAlignment = Alignment.Center,
            ) { if (checked) Icon(Icons.Default.Check, null, Modifier.size(14.dp), tint = p.onPrimary) }
            Spacer(Modifier.width(10.dp))
        }
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            when {
                isColor -> Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(colorHex?.let { parseColor(it) } ?: p.blue))
                s.kind == ClipKind.Image -> Box(Modifier.size(32.dp).clip(RoundedCornerShape(7.dp)).background(p.bgElevated)) {
                    BlobImage(s.thumbRef, Modifier.fillMaxSize(), maxEdge = 160, contentScale = ContentScale.Crop)
                }
                else -> CxIcon(clipIcon(s.kind, s.subtype), 18.dp, if (active) p.textPrimary else p.textMuted)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.pinOrder != null) {
                    Icon(Icons.Default.PushPin, null, Modifier.size(12.dp), tint = p.blue)
                    Spacer(Modifier.width(4.dp))
                }
                if (s.isFavorite) {
                    Icon(Icons.Default.Star, null, Modifier.size(12.dp), tint = p.amber)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    highlighted(title, query, p.blueSoft),
                    fontSize = CxSize.titleSp,
                    lineHeight = 18.sp,
                    fontFamily = if (mono) MonoFont else null,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = p.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                if (s.matchSnippet != null) highlighted(subtitle, query, p.blueSoft) else androidx.compose.ui.text.AnnotatedString(subtitle),
                fontSize = CxSize.subSp,
                lineHeight = 15.sp,
                color = p.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(formatClipTime(s.updatedAtMs), fontSize = 12.sp, color = p.textMuted, maxLines = 1)
        if (ix < 9) {
            Spacer(Modifier.width(6.dp))
            QuickIndexBadge(ix)
        }
    }
}

/** 分组 ▾ in the filter strip (desktop group popover). */
@Composable
fun GroupFilter(groups: List<GroupEntity>, groupId: Long?, onSelect: (Long?) -> Unit) {
    val p = LocalCx.current
    var open by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        val name = groups.firstOrNull { it.id == groupId }?.name
        Box(
            Modifier.clip(RoundedCornerShape(7.dp)).background(if (name != null || open) p.blueSoft else Color.Transparent)
                .clickable { open = true }.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text((name ?: tr("groups.filter_btn")) + " ▾", fontSize = 12.sp, color = if (name != null || open) p.blue else p.textMuted, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(10.dp), containerColor = p.bgSurface, shadowElevation = 10.dp) {
            DropdownMenuItem(text = { Text(tr("groups.all"), fontSize = 14.sp) }, onClick = { onSelect(null); open = false })
            for (g in groups) DropdownMenuItem(
                text = { Text(g.name, fontSize = 14.sp, color = if (g.id == groupId) p.blue else p.textPrimary) },
                onClick = { onSelect(g.id); open = false },
            )
            HorizontalDivider(color = p.bgHover)
            DropdownMenuItem(text = { Text(tr("groups.new_btn"), fontSize = 14.sp, color = p.blue) }, onClick = { open = false; create = true })
            if (groupId != null) {
                DropdownMenuItem(text = { Text(tr("groups.delete"), fontSize = 14.sp, color = p.red) }, onClick = {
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
        containerColor = LocalCx.current.bgSurface,
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = { OutlinedTextField(v, { v = it }, placeholder = { Text(placeholder) }, singleLine = true, shape = RoundedCornerShape(10.dp)) },
        confirmButton = { TextButton(onClick = { onConfirm(v) }) { Text(tr("common.ok")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("common.cancel")) } },
    )
}

@Composable
fun GroupPickerDialog(groups: List<GroupEntity>, current: Long?, onDismiss: () -> Unit, onPick: (Long?) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val p = LocalCx.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.bgSurface,
        title = { Text(tr("context_menu.assign_group"), fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                ListItem(
                    headlineContent = { Text(tr("groups.ungrouped")) },
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (current == null) p.bgSelected else Color.Transparent).clickable { onPick(null) },
                    colors = colors,
                    trailingContent = { if (current == null) Icon(Icons.Default.Check, null, tint = p.blue) },
                )
                for (g in groups) {
                    ListItem(
                        headlineContent = { Text(g.name) },
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (current == g.id) p.bgSelected else Color.Transparent).clickable { onPick(g.id) },
                        colors = colors,
                        trailingContent = { if (current == g.id) Icon(Icons.Default.Check, null, tint = p.blue) },
                    )
                }
                if (groups.isEmpty()) Text(tr("groups.empty"), fontSize = 12.sp, color = p.textMuted, textAlign = TextAlign.Start)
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

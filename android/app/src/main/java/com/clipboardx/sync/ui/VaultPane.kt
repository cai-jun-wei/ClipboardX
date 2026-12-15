package com.clipboardx.sync.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clipboardx.core.PasswordGenerator
import com.clipboardx.sync.App
import com.clipboardx.sync.ClipActions
import com.clipboardx.sync.tr
import com.clipboardx.sync.vault.VaultItem
import kotlinx.coroutines.launch

/** "Accounts" tab: the encrypted vault, gated by the unlock policy. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VaultPane(query: String, onUnlock: () -> Unit) {
    val vault = App.vault
    val unlocked by vault.unlockedState.collectAsState()
    LaunchedEffect(Unit) { vault.isUnlocked() }
    if (!unlocked) {
        Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(40.dp))
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(LocalCx.current.amberSoft), contentAlignment = Alignment.Center) {
                CxIcon(AppIcon.Key, 20.dp, LocalCx.current.amber)
            }
            Spacer(Modifier.height(12.dp))
            Text(tr("vault.locked_title"), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = LocalCx.current.textPrimary)
            Spacer(Modifier.height(6.dp))
            Text(tr("vault.unlock_hint"), fontSize = 12.sp, color = LocalCx.current.textMuted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(18.dp))
            CxPrimaryButton(tr("vault.unlock_btn"), onUnlock)
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by vault.entries.collectAsState(initial = emptyList())
    val shown = remember(all, query) { vault.filter(all, query) }
    var editing by remember { mutableStateOf<VaultItem?>(null) }

    Box(Modifier.fillMaxSize()) {
        if (all.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(40.dp))
                Text(tr("vault.empty_title"), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(tr("vault.empty_hint"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("vault.count_entries", "count" to shown.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vault.lock() }) { Text(tr("vault.lock_btn")) }
                }
                LazyColumn(contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 88.dp)) {
                    items(shown, key = { it.id }) { e ->
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 2.dp).height(CxSize.rowHeight).clip(RoundedCornerShape(10.dp))
                                .combinedClickable(onClick = { editing = e })
                                .padding(start = 10.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { CxIcon(AppIcon.Key, 18.dp, LocalCx.current.amber) }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.title, fontSize = CxSize.titleSp, color = LocalCx.current.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(e.username, e.url).filter { it.isNotBlank() }.joinToString(" · "), fontSize = CxSize.subSp, color = LocalCx.current.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { ClipActions.copySecret(context, e.username, isPassword = false) }) { Icon(Icons.Default.Person, tr("vault.copy_username"), tint = LocalCx.current.textSecondary) }
                            IconButton(onClick = { ClipActions.copySecret(context, e.password, isPassword = true) }) { Icon(Icons.Default.Key, tr("vault.copy_password"), tint = LocalCx.current.amber) }
                        }
                    }
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).padding(16.dp).size(48.dp).clip(RoundedCornerShape(14.dp)).background(LocalCx.current.blue)
                .clickable { editing = VaultItem(0, "", "", "", "", "", false, 0) },
            contentAlignment = Alignment.Center,
        ) { CxIcon(AppIcon.Plus, 18.dp, LocalCx.current.onPrimary) }
    }

    editing?.let { item ->
        VaultEditor(
            item,
            onDismiss = { editing = null },
            onSave = { v -> editing = null; scope.launch { vault.save(v) } },
            onDelete = { editing = null; scope.launch { vault.delete(item.id) } },
        )
    }
}

@Composable
fun VaultEditor(item: VaultItem, onDismiss: () -> Unit, onSave: (VaultItem) -> Unit, onDelete: () -> Unit) {
    var title by remember { mutableStateOf(item.title) }
    var user by remember { mutableStateOf(item.username) }
    var pass by remember { mutableStateOf(item.password) }
    var url by remember { mutableStateOf(item.url) }
    var note by remember { mutableStateOf(item.note) }
    var auto by remember { mutableStateOf(item.autoSubmit) }
    var show by remember { mutableStateOf(item.id == 0L) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(if (item.id == 0L) "vault.new_title" else "vault.edit_title")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text(tr("vault.title_label")) }, singleLine = true)
                OutlinedTextField(user, { user = it }, label = { Text(tr("vault.username_label")) }, singleLine = true)
                OutlinedTextField(
                    pass, { pass = it }, label = { Text(tr("vault.password_label")) }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility, tr(if (show) "vault.hide" else "vault.show")) }
                    },
                )
                TextButton(onClick = { pass = PasswordGenerator.generate(20); show = true }) { Text(tr("vault.generate_pw")) }
                OutlinedTextField(url, { url = it }, label = { Text(tr("vault.url_label")) }, supportingText = { Text(tr("vault.url_hint")) }, singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text(tr("vault.note_label")) }, minLines = 2)
                SwitchRow(tr("vault.auto_submit_label"), null, auto) { auto = it }
                if (item.id != 0L) {
                    TextButton(onClick = { confirmDelete = true }) { Text(tr("preview.delete"), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = { onSave(item.copy(title = title, username = user, password = pass, url = url, note = note, autoSubmit = auto)) },
            ) { Text(tr("vault.save_btn")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("vault.cancel_btn")) } },
    )
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("vault.confirm_delete")) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(tr("preview.delete")) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("common.cancel")) } },
        )
    }
    Spacer(Modifier.width(0.dp))
}

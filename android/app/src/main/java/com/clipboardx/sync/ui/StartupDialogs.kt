package com.clipboardx.sync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.clipboardx.sync.A11yCaptureState
import com.clipboardx.sync.App
import com.clipboardx.sync.BuildConfig
import com.clipboardx.sync.I18n
import com.clipboardx.sync.Updater
import com.clipboardx.sync.tr
import kotlinx.coroutines.launch

/** Shown on app entry when background capture (accessibility) is not running, so phone → PC sync silently stops. */
@Composable
fun A11yOffDialog(state: A11yCaptureState, onFix: () -> Unit, onDismiss: () -> Unit) {
    val body = when (state) {
        A11yCaptureState.EnabledNotRunning -> tr("startup.a11y_not_running")
        A11yCaptureState.DroppedBySystem -> tr("startup.a11y_dropped")
        else -> tr("startup.a11y_off")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("startup.a11y_title")) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onFix) { Text(tr("startup.a11y_fix")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("startup.later")) } },
    )
}

/** New-version popup: release notes, download with progress, install. */
@Composable
fun UpdateDialog(r: Updater.Release, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableIntStateOf(-1) }
    val downloading = progress in 0..99
    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        title = { Text(tr("startup.update_title", "version" to r.version)) },
        text = {
            Column {
                Text(tr("startup.update_current", "version" to BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (r.notes.isNotBlank()) {
                    Box(
                        Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(max = 320.dp)
                            .background(LocalCx.current.bgCode, RoundedCornerShape(10.dp))
                            .verticalScroll(rememberScrollState()).padding(12.dp),
                    ) { MarkdownText(r.notes, fullChangelogLabel = tr("settings.about.full_changelog")) }
                }
                if (progress in 0..100) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
                    Text(tr("settings.about.downloading", "pct" to progress), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = r.apkUrl != null && !downloading, onClick = {
                if (!Updater.canInstall(context)) {
                    App.toast(I18n.t("settings.about.install_permission"))
                    Updater.openInstallPermission(context)
                    return@TextButton
                }
                progress = 0
                scope.launch {
                    runCatching { Updater.download(context, r) { pct -> progress = pct } }
                        .onSuccess { f -> progress = 100; Updater.install(context, f) }
                        .onFailure { progress = -1; App.toast(it.message ?: "error") }
                }
            }) { Text(tr("startup.update_now")) }
        },
        dismissButton = {
            Column {
                TextButton(enabled = !downloading, onClick = onDismiss) { Text(tr("startup.later")) }
                TextButton(enabled = !downloading, onClick = { App.prefs.ignoredUpdateVersion = r.version; onDismiss() }) {
                    Text(tr("settings.about.ignore_version"))
                }
            }
        },
    )
}

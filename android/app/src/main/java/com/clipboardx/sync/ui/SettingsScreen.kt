package com.clipboardx.sync.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.clipboardx.core.CbxArchive
import com.clipboardx.core.CbxException
import com.clipboardx.core.RetentionPolicy
import com.clipboardx.core.VaultUnlockPolicy
import com.clipboardx.sync.A11yCaptureState
import com.clipboardx.sync.Api
import com.clipboardx.sync.App
import com.clipboardx.sync.BuildConfig
import com.clipboardx.sync.I18n
import com.clipboardx.sync.MediaAccess
import com.clipboardx.sync.Prefs
import com.clipboardx.sync.SyncRepository
import com.clipboardx.sync.SyncStatus
import com.clipboardx.sync.Updater
import com.clipboardx.sync.data.HistoryRepository
import com.clipboardx.sync.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the settings screen needs from the activity (pickers, permissions, services). */
interface SettingsHost {
    fun applyServices()
    fun onLocaleChanged()
    fun pickExport(onUri: (Uri) -> Unit)
    fun pickImport(onUri: (Uri) -> Unit)
    fun unlockVault(onResult: (Boolean) -> Unit)
    fun canDrawOverlays(): Boolean
    fun openOverlayPermission()
    fun isAutofillEnabled(): Boolean
    fun openAutofillSettings()
    fun accessibilityCaptureState(): A11yCaptureState
    fun openAccessibilitySettings()
    fun isIgnoringBatteryOptimizations(): Boolean
    fun requestIgnoreBatteryOptimizations()
    fun openLaunchManagement()
    fun openAppDetails()
    fun screenshotAccess(): MediaAccess
    /** Asks for photo access (READ_MEDIA_IMAGES / READ_EXTERNAL_STORAGE) and reports what was granted. */
    fun requestScreenshotAccess(onResult: (MediaAccess) -> Unit)
}

enum class SettingsSection(val i18nKey: String) {
    General("settings.nav.general"),
    Appearance("settings.nav.appearance"),
    VaultPrivacy("settings.nav.vault_privacy"),
    StorageBackup("settings.nav.storage_backup"),
    Sync("settings.nav.sync"),
    AboutUpdates("settings.nav.about_updates"),
}

/** Desktop settings-center glyph per section. */
private val SettingsSection.icon: AppIcon
    get() = when (this) {
        SettingsSection.General -> AppIcon.Settings
        SettingsSection.Appearance -> AppIcon.Eye
        SettingsSection.VaultPrivacy -> AppIcon.Shield
        SettingsSection.StorageBackup -> AppIcon.Download
        SettingsSection.Sync -> AppIcon.Upload
        SettingsSection.AboutUpdates -> AppIcon.CheckUpdate
    }

/**
 * Settings center (desktop `settings/mod.rs`: left nav 164 + content card). Phones show the nav as
 * its own page; wide screens show nav and content side by side.
 */
@Composable
fun SettingsScreen(host: SettingsHost, onBack: () -> Unit, initial: SettingsSection? = null) {
    var section by rememberSaveable { mutableStateOf(initial) }
    val cx = LocalCx.current
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize().background(cx.bgWindow).windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val wide = maxWidth >= 720.dp
        BackHandler { if (section != null && !wide) section = null else onBack() }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CxIconButton(AppIcon.Back, onClick = { if (section != null && !wide) section = null else onBack() }, contentDescription = tr("settings.back"))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (wide) tr("settings.title") else section?.let { tr(it.i18nKey) } ?: tr("settings.title"),
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, color = cx.textPrimary,
                )
            }
            if (wide) {
                val current = section ?: SettingsSection.General
                Row(Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                    Column(Modifier.width(200.dp)) {
                        for (s in SettingsSection.entries) SettingsNavItem(s, s == current) { section = s }
                    }
                    Spacer(Modifier.width(8.dp))
                    SettingsContent(current, host, Modifier.weight(1f))
                }
            } else {
                when (val s = section) {
                    null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                        CxCard(Modifier.fillMaxWidth(), padding = PaddingValues(6.dp)) {
                            for (it in SettingsSection.entries) SettingsNavItem(it, false, chevron = true) { section = it }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(tr("settings.about.version", "version" to BuildConfig.VERSION_NAME), fontSize = 12.sp, color = cx.textMuted, modifier = Modifier.padding(horizontal = 6.dp))
                    }
                    else -> SettingsContent(s, host, Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, bottom = 10.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsNavItem(s: SettingsSection, active: Boolean, chevron: Boolean = false, onClick: () -> Unit) {
    val cx = LocalCx.current
    Row(
        Modifier.fillMaxWidth().height(if (chevron) 48.dp else 40.dp).clip(RoundedCornerShape(8.dp))
            .background(if (active) cx.bgSelected else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 12.dp).testTag("nav-${s.name}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CxIcon(s.icon, 16.dp, if (active) cx.blue else cx.textSecondary)
        Spacer(Modifier.width(10.dp))
        Text(tr(s.i18nKey), fontSize = 14.sp, fontWeight = if (active) FontWeight.Medium else FontWeight.Normal, color = if (active) cx.blue else cx.textPrimary, modifier = Modifier.weight(1f))
        if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), tint = cx.textMuted)
    }
}

@Composable
private fun SettingsContent(section: SettingsSection, host: SettingsHost, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).background(LocalCx.current.bgSurface)
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        when (section) {
            SettingsSection.General -> GeneralSection(host)
            SettingsSection.Appearance -> AppearanceSection()
            SettingsSection.VaultPrivacy -> VaultPrivacySection(host)
            SettingsSection.StorageBackup -> StorageSection(host)
            SettingsSection.Sync -> SyncSection(host)
            SettingsSection.AboutUpdates -> AboutSection()
        }
        Spacer(Modifier.height(20.dp))
    }
}

/** Segmented choice (desktop `clean_segment_bar`: track on bg/code, active pill bg/selected + blue). */
@Composable
private fun <T> ChoiceRow(options: List<T>, selected: T, label: @Composable (T) -> String, onPick: (T) -> Unit) {
    val cx = LocalCx.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(cx.bgCode).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (o in options) {
            val active = o == selected
            Box(
                Modifier.weight(1f).heightIn(min = 34.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (active) cx.bgSelected else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onPick(o) }.padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(o), fontSize = 13.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = if (active) cx.blue else cx.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun GeneralSection(host: SettingsHost) {
    val p = App.prefs
    val v by p.version.collectAsState()
    v.let { }
    SectionTitle(tr("settings.general.language"))
    ChoiceRow(listOf("system", "zh-CN", "en-US"), p.locale, { if (it == "system") tr("settings.general.lang_system") else if (it == "zh-CN") "简体中文" else "English" }) {
        p.locale = it
        I18n.apply(it)
        host.onLocaleChanged()
    }
    SectionTitle(tr("settings.nav.general"))
    SwitchRow(tr("settings.general.capture_on_open"), tr("settings.general.capture_on_open_sub"), p.captureOnOpen) { p.captureOnOpen = it }
    SwitchRow(tr("settings.general.tap_to_copy"), tr("settings.general.tap_to_copy_sub"), p.tapToCopy) { p.tapToCopy = it }
    SwitchRow(tr("settings.general.bubble"), tr("settings.general.bubble_sub"), p.bubbleEnabled && host.canDrawOverlays()) { on ->
        if (on && !host.canDrawOverlays()) {
            App.toast(I18n.t("settings.general.bubble_permission"))
            p.bubbleEnabled = true
            host.openOverlayPermission()
        } else {
            p.bubbleEnabled = on
            host.applyServices()
        }
    }
    SwitchRow(tr("settings.general.background"), tr("settings.general.background_sub"), p.backgroundSync) {
        p.backgroundSync = it
        host.applyServices()
    }
    Spacer(Modifier.height(8.dp))
    Text(tr("settings.general.tile_hint"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    BackgroundCaptureRows(host)
}

/** 后台捕获（无障碍）与保持后台运行。状态在每次回到本页（从系统设置返回）时重新读取。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundCaptureRows(host: SettingsHost) {
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val state = remember(resumeTick) { host.accessibilityCaptureState() }
    val batteryOk = remember(resumeTick) { host.isIgnoringBatteryOptimizations() }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val extra = LocalExtraColors.current

    SectionTitle(tr("settings.general.bg_capture"))
    Text(tr("settings.general.bg_capture_sub"), style = MaterialTheme.typography.bodySmall, color = muted)
    Spacer(Modifier.height(6.dp))
    val (stateKey, stateColor) = when (state) {
        A11yCaptureState.Running -> "settings.general.bg_capture_running" to extra.green
        A11yCaptureState.EnabledNotRunning -> "settings.general.bg_capture_not_running" to MaterialTheme.colorScheme.error
        A11yCaptureState.DroppedBySystem -> "settings.general.bg_capture_dropped" to MaterialTheme.colorScheme.error
        A11yCaptureState.Off -> "settings.general.bg_capture_off" to muted
    }
    Text(tr(stateKey), style = MaterialTheme.typography.bodyMedium, color = stateColor)
    CxOutlinedButton(onClick = { host.openAccessibilitySettings() }) { Text(tr("settings.general.bg_capture_open")) }
    Text(tr("settings.general.bg_capture_disclosure"), style = MaterialTheme.typography.bodySmall, color = muted)

    SectionTitle(tr("settings.general.keep_alive"))
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("settings.general.battery"), style = MaterialTheme.typography.bodyLarge)
            Text(
                tr(if (batteryOk) "settings.general.battery_on" else "settings.general.battery_off"),
                style = MaterialTheme.typography.bodySmall,
                color = if (batteryOk) extra.green else muted,
            )
        }
        if (!batteryOk) TextButton(onClick = { host.requestIgnoreBatteryOptimizations() }) { Text(tr("settings.general.battery_request")) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CxOutlinedButton(onClick = { host.openLaunchManagement() }) { Text(tr("settings.general.launch_mgmt")) }
        TextButton(onClick = { host.openAppDetails() }) { Text(tr("settings.general.app_details")) }
    }
    Text(tr("settings.general.keep_alive_steps"), style = MaterialTheme.typography.bodySmall, color = muted)
}

@Composable
private fun AppearanceSection() {
    val p = App.prefs
    val v by p.version.collectAsState()
    v.let { }
    SectionTitle(tr("settings.appearance.theme_mode"))
    ChoiceRow(ThemeMode.entries, p.themeMode, {
        when (it) {
            ThemeMode.System -> tr("settings.appearance.mode_system")
            ThemeMode.AlwaysDark -> tr("settings.appearance.mode_dark")
            ThemeMode.AlwaysLight -> tr("settings.appearance.mode_light")
        }
    }) { p.themeMode = it }
    SectionTitle(tr("settings.appearance.dark_palette"))
    ChoiceRow(ThemeId.DARK, p.darkTheme, { it.displayName }) { p.darkTheme = it }
    SectionTitle(tr("settings.appearance.light_palette"))
    ChoiceRow(ThemeId.LIGHT, p.lightTheme, { it.displayName }) { p.lightTheme = it }
    SectionTitle(tr("settings.appearance.font_scale"))
    ChoiceRow(UiFontScale.entries, p.fontScale, { tr(it.i18nKey) }) { p.fontScale = it }
}

@Composable
private fun VaultPrivacySection(host: SettingsHost) {
    val p = App.prefs
    val v by p.version.collectAsState()
    v.let { }
    SectionTitle(tr("settings.vault_privacy.unlock_policy"))
    ChoiceRow(VaultUnlockPolicy.entries, p.vaultUnlockPolicy, {
        when (it) {
            VaultUnlockPolicy.TrustedDeviceNoPrompt -> tr("settings.vault_privacy.policy_trusted")
            VaultUnlockPolicy.PromptWithTimeout -> tr("settings.vault_privacy.policy_timeout", "mins" to p.vaultTimeoutMinutes)
            VaultUnlockPolicy.OncePerSession -> tr("settings.vault_privacy.policy_session")
        }
    }) { policy ->
        // Relaxing the policy requires proving you can unlock first.
        host.unlockVault { ok -> if (ok) { p.vaultUnlockPolicy = policy; App.vault.isUnlocked() } }
    }
    if (p.vaultUnlockPolicy == VaultUnlockPolicy.PromptWithTimeout) {
        Spacer(Modifier.height(8.dp))
        NumberField(tr("settings.vault_privacy.timeout"), p.vaultTimeoutMinutes) { p.vaultTimeoutMinutes = it }
    }
    TextButton(onClick = { App.vault.lock(); App.toast(I18n.t("vault.locked_title")) }) { Text(tr("settings.vault_privacy.lock_now")) }

    SectionTitle(tr("settings.vault_privacy.autofill"))
    Text(tr("settings.vault_privacy.autofill_sub"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row {
        if (host.isAutofillEnabled()) Text(tr("settings.vault_privacy.autofill_on"), color = LocalExtraColors.current.green, modifier = Modifier.padding(12.dp))
        else TextButton(onClick = { host.openAutofillSettings() }) { Text(tr("settings.vault_privacy.autofill_open")) }
    }

    SectionTitle(tr("settings.nav.vault_privacy"))
    SwitchRow(tr("settings.vault_privacy.ignore_confidential"), tr("settings.vault_privacy.ignore_confidential_sub"), p.ignoreConfidential) { p.ignoreConfidential = it }
    SwitchRow(tr("settings.vault_privacy.clear_secrets"), tr("settings.vault_privacy.clear_secrets_sub"), p.clearCopiedSecrets) { p.clearCopiedSecrets = it }

    SectionTitle(tr("settings.vault_privacy.blacklist_title"))
    Text(tr("settings.vault_privacy.blacklist_sub"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    var newPkg by remember { mutableStateOf("") }
    for (pkg in p.appBlacklist) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(pkg, fontFamily = MonoFont, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { p.appBlacklist = p.appBlacklist - pkg }) { Text("✕") }
        }
    }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        OutlinedTextField(newPkg, { newPkg = it }, placeholder = { Text(tr("settings.vault_privacy.blacklist_placeholder")) }, singleLine = true, modifier = Modifier.weight(1f))
        TextButton(onClick = { if (newPkg.isNotBlank()) { p.appBlacklist = p.appBlacklist + newPkg.trim(); newPkg = "" } }) { Text(tr("settings.vault_privacy.add_btn")) }
    }
}

@Composable
private fun NumberField(label: String, value: Int, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text,
        { t -> text = t.filter { it.isDigit() }.take(7); text.toIntOrNull()?.let { if (it > 0) onChange(it) } },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun StorageSection(host: SettingsHost) {
    val p = App.prefs
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val count by App.history.count.collectAsState(initial = 0)
    var usage by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pass by remember { mutableStateOf("") }
    var includeVault by remember { mutableStateOf(true) }
    var importAsk by remember { mutableStateOf<Uri?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(count) {
        usage = withContext(Dispatchers.IO) {
            I18n.t(
                "settings.storage.items", "count" to count,
                "db" to HistoryRepository.formatBytes(App.history.dbBytesOnDisk()),
                "blobs" to HistoryRepository.formatBytes(App.history.blobBytesOnDisk()),
            )
        }
    }
    SectionTitle(tr("settings.storage.total_usage"))
    Text(usage, style = MaterialTheme.typography.bodyMedium)

    SectionTitle(tr("settings.storage.retention_title"))
    val r = p.retention
    NumberField(tr("settings.storage.keep_days_label"), r.maxDays) { p.retention = p.retention.copy(maxDays = it) }
    Spacer(Modifier.height(6.dp))
    NumberField(tr("settings.storage.max_items_label"), r.maxItems) { p.retention = p.retention.copy(maxItems = it) }
    Spacer(Modifier.height(6.dp))
    NumberField(tr("settings.storage.max_size_label"), (r.maxItemBytes / (1024 * 1024)).toInt()) { p.retention = p.retention.copy(maxItemBytes = it.toLong() * 1024 * 1024) }
    Row {
        TextButton(onClick = {
            scope.launch {
                val n = withContext(Dispatchers.IO) { App.history.prune(p.retention) }
                App.toast(I18n.t("settings.storage.pruned_msg", "count" to n))
            }
        }) { Text(tr("settings.storage.prune_now")) }
        TextButton(onClick = { confirmClear = true }) { Text(tr("settings.storage.clear_unpinned"), color = MaterialTheme.colorScheme.error) }
    }

    SectionTitle(tr("settings.storage.cbx_title"))
    Text(tr("settings.storage.cbx_sub"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(pass, { pass = it }, placeholder = { Text(tr("settings.storage.cbx_pass_placeholder")) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    SwitchRow(tr("settings.storage.cbx_include_vault"), null, includeVault) { includeVault = it }
    if (busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(tr("settings.storage.working"), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CxButton(enabled = !busy, onClick = {
            val run = {
                host.pickExport { uri ->
                    busy = true
                    scope.launch {
                        val msg = withContext(Dispatchers.IO) {
                            runCatching {
                                val vault = if (includeVault && App.vault.isUnlocked()) App.vault.toCbx(App.vault.all()) else emptyList()
                                context.contentResolver.openOutputStream(uri)!!.use { os ->
                                    App.history.exportCbx(os, vault, pass.takeIf { it.isNotEmpty() }?.toByteArray())
                                }
                            }.fold(
                                { I18n.t("settings.storage.cbx_export_ok", "clips" to it.history, "groups" to it.groups, "vault" to it.vault) },
                                { I18n.t("settings.storage.cbx_failed", "msg" to it.message) },
                            )
                        }
                        busy = false
                        App.toast(msg)
                    }
                }
            }
            if (includeVault && !App.vault.isUnlocked()) host.unlockVault { run() } else run()
        }) { Text(tr("settings.storage.cbx_export")) }
        CxOutlinedButton(enabled = !busy, onClick = { host.pickImport { uri -> importAsk = uri } }) { Text(tr("settings.storage.cbx_import")) }
    }

    importAsk?.let { uri ->
        var encrypted by remember(uri) { mutableStateOf<Boolean?>(null) }
        var importPass by remember(uri) { mutableStateOf("") }
        LaunchedEffect(uri) {
            encrypted = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)!!.use { CbxArchive.readManifest(it).encrypted } }.getOrDefault(false)
            }
        }
        val doImport: () -> Unit = {
            importAsk = null
            busy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching {
                        val (stats, vault) = context.contentResolver.openInputStream(uri)!!.use {
                            App.history.importCbx(it, importPass.takeIf { p -> p.isNotEmpty() }?.toByteArray())
                        }
                        val v = if (vault.isNotEmpty() && App.vault.isUnlocked()) App.vault.importEntries(vault) else 0
                        stats.copy(vault = v)
                    }.fold(
                        { I18n.t("settings.storage.cbx_import_ok", "imported" to it.history, "skipped" to it.skipped, "vault" to it.vault) },
                        { if (it is CbxException.BadPassphrase) I18n.t("settings.storage.cbx_bad_pass") else I18n.t("settings.storage.cbx_failed", "msg" to it.message) },
                    )
                }
                busy = false
                App.toast(msg)
            }
        }
        if (encrypted == false) {
            LaunchedEffect(uri) { if (!App.vault.isUnlocked()) host.unlockVault { doImport() } else doImport() }
        } else if (encrypted == true) {
            AlertDialog(
                onDismissRequest = { importAsk = null },
                title = { Text(tr("settings.storage.cbx_import")) },
                text = {
                    Column {
                        Text(tr("settings.storage.cbx_need_pass"))
                        OutlinedTextField(importPass, { importPass = it }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    }
                },
                confirmButton = { TextButton(onClick = { if (!App.vault.isUnlocked()) host.unlockVault { doImport() } else doImport() }) { Text(tr("common.ok")) } },
                dismissButton = { TextButton(onClick = { importAsk = null }) { Text(tr("common.cancel")) } },
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(tr("settings.storage.clear_unpinned")) },
            text = { Text(tr("settings.storage.clear_confirm")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { App.history.clearUnprotected() }
                        App.toast(I18n.t("toast.deleted", "count" to n))
                    }
                }) { Text(tr("preview.delete")) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(tr("common.cancel")) } },
        )
    }
}

@Composable
private fun SyncSection(host: SettingsHost) {
    val p = App.prefs
    val scope = rememberCoroutineScope()
    val v by p.version.collectAsState()
    v.let { }
    val status by SyncRepository.status.collectAsState()
    var server by remember { mutableStateOf(p.serverUrl.ifBlank { "https://clipboardx-sync.junweicai57.workers.dev" }) }
    var code by remember { mutableStateOf(p.pairCode) }
    var name by remember { mutableStateOf(p.deviceName) }
    var generating by remember { mutableStateOf(false) }

    Text(tr("settings.sync.enable_sub"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(4.dp))
    Text(tr("settings.sync.privacy_note"), style = MaterialTheme.typography.bodySmall, color = LocalExtraColors.current.amber)
    SectionTitle(
        if (!p.isPaired) tr("settings.sync.not_paired") else when (val s = status) {
            SyncStatus.Connected -> tr("settings.sync.status_connected")
            SyncStatus.Connecting -> tr("settings.sync.status_connecting")
            SyncStatus.Disconnected -> tr("settings.sync.status_stopped")
            is SyncStatus.Error -> tr("settings.sync.status_error", "msg" to s.message)
        },
    )
    OutlinedTextField(server, { server = it }, label = { Text(tr("settings.sync.server")) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        OutlinedTextField(
            code, { code = Prefs.normalizeCode(it) }, label = { Text(tr("settings.sync.code")) }, placeholder = { Text(tr("settings.sync.code_placeholder")) },
            singleLine = true, modifier = Modifier.weight(1f),
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonoFont),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        )
        Spacer(Modifier.width(8.dp))
        CxOutlinedButton(enabled = !generating, onClick = {
            if (server.isBlank()) { App.toast(I18n.t("settings.sync.need_server")); return@CxOutlinedButton }
            generating = true
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { Api.requestPairCode(server) } }
                    .onSuccess { code = it }
                    .onFailure { App.toast(I18n.t("toast.send_failed", "msg" to it.message)) }
                generating = false
            }
        }) { Text(tr("settings.sync.generate")) }
    }
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(name, { name = it }, label = { Text(tr("settings.sync.device_name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        CxButton(onClick = {
            when {
                server.isBlank() -> App.toast(I18n.t("settings.sync.need_server"))
                !Prefs.isValidCode(code) -> App.toast(I18n.t("settings.sync.invalid_code"))
                else -> {
                    p.serverUrl = Api.normalizeBase(server)
                    p.pairCode = code
                    p.deviceName = name
                    SyncRepository.reconnect()
                    host.applyServices()
                    App.toast(I18n.t("settings.sync.saved"))
                }
            }
        }) { Text(tr("settings.sync.save")) }
        if (p.isPaired) CxOutlinedButton(onClick = { p.unpair(); code = ""; SyncRepository.reconnect(); host.applyServices() }) { Text(tr("settings.sync.unpair")) }
    }
    SectionTitle(tr("settings.nav.sync"))
    SwitchRow(tr("settings.sync.auto_write"), null, p.autoCopy) { p.autoCopy = it }
    SwitchRow(tr("settings.sync.auto_send"), null, p.autoSendOnOpen) { p.autoSendOnOpen = it }
    SwitchRow(tr("settings.sync.send_images"), null, p.sendImages) { p.sendImages = it }
    ScreenshotSyncRow(host)
    ImeBridgeRows()
    CaptureLogRows()
    if (p.isPaired) {
        TextButton(onClick = {
            scope.launch {
                SyncRepository.clearRemote().onSuccess { App.toast(I18n.t("settings.sync.cleared")) }
                    .onFailure { App.toast(I18n.t("toast.send_failed", "msg" to it.message)) }
            }
        }) { Text(tr("settings.sync.clear_remote"), color = MaterialTheme.colorScheme.error) }
    }
}

/** 后台（无障碍）捕获记录：只显示步骤和错误，不含剪贴板内容。 */
@Composable
private fun CaptureLogRows() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { com.clipboardx.sync.CaptureLog.load(context) }
    val lines by com.clipboardx.sync.CaptureLog.lines.collectAsState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SectionTitle(tr("settings.sync.capture_log"))
    Text(tr("settings.sync.capture_log_sub"), style = MaterialTheme.typography.bodySmall, color = muted)
    if (lines.isEmpty()) {
        Text(tr("settings.sync.capture_log_empty"), style = MaterialTheme.typography.bodySmall, color = muted)
    } else {
        Text(lines.take(12).joinToString("\n"), style = MaterialTheme.typography.bodySmall,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        androidx.compose.foundation.layout.Row {
            TextButton(onClick = {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("ClipboardX log", lines.joinToString("\n")))
                App.toast(I18n.t("settings.sync.capture_log_copied"))
            }) { Text(tr("settings.sync.capture_log_copy")) }
            TextButton(onClick = { com.clipboardx.sync.CaptureLog.clear(context) }) { Text(tr("settings.sync.capture_log_clear")) }
        }
    }
}

/** ClipboardX 输入法桥接状态。每次回到本页重新读取（用户可能刚装好或刚切换了输入法）。 */
@Composable
private fun ImeBridgeRows() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val lastSeen by com.clipboardx.sync.ime.ImeBridge.lastSeen.collectAsState()
    val status = remember(resumeTick, lastSeen) { com.clipboardx.sync.ime.ImeBridge.status(context) }
    val permitted = remember(resumeTick) { com.clipboardx.sync.ime.ImeBridge.imeHasPermission(context) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val extra = LocalExtraColors.current
    SectionTitle(tr("settings.ime.title"))
    Text(tr("settings.ime.sub"), style = MaterialTheme.typography.bodySmall, color = muted)
    Spacer(Modifier.height(6.dp))
    val (line, color) = when {
        status != com.clipboardx.sync.ime.ImeBridgeStatus.NOT_INSTALLED && !permitted ->
            tr("settings.ime.no_permission") to MaterialTheme.colorScheme.error
        status == com.clipboardx.sync.ime.ImeBridgeStatus.CONNECTED -> tr("settings.ime.connected", "ago" to
            android.text.format.DateUtils.getRelativeTimeSpanString(lastSeen).toString()) to extra.green
        status == com.clipboardx.sync.ime.ImeBridgeStatus.INSTALLED_NOT_SEEN -> tr("settings.ime.not_seen") to muted
        status == com.clipboardx.sync.ime.ImeBridgeStatus.INSTALLED_NOT_DEFAULT -> tr("settings.ime.not_default") to MaterialTheme.colorScheme.error
        else -> tr("settings.ime.not_installed") to muted
    }
    Text(line, style = MaterialTheme.typography.bodyMedium, color = color)
    if (status == com.clipboardx.sync.ime.ImeBridgeStatus.NOT_INSTALLED) {
        CxOutlinedButton(onClick = {
            runCatching {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://github.com/cai-jun-wei/ClipboardX-IME/releases/latest"))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }) { Text(tr("settings.ime.download")) }
    } else if (status == com.clipboardx.sync.ime.ImeBridgeStatus.INSTALLED_NOT_DEFAULT) {
        CxOutlinedButton(onClick = {
            (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.showInputMethodPicker()
        }) { Text(tr("settings.ime.choose")) }
    }
}

/** 自动同步截图：开启时申请相册读取权限；Android 14 只允许部分照片时提示改为允许全部。 */
@Composable
private fun ScreenshotSyncRow(host: SettingsHost) {
    val p = App.prefs
    val v by p.version.collectAsState()
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val access = remember(resumeTick, v) { host.screenshotAccess() }
    SwitchRow(
        tr("settings.sync.auto_screenshots"),
        tr("settings.sync.auto_screenshots_sub"),
        p.autoSyncScreenshots && access != MediaAccess.Denied,
    ) { on ->
        when {
            !on -> {
                p.autoSyncScreenshots = false
                host.applyServices()
            }
            !p.isPaired -> App.toast(I18n.t("settings.sync.screenshots_need_pair"))
            access == MediaAccess.Full -> {
                p.autoSyncScreenshots = true
                host.applyServices()
            }
            else -> host.requestScreenshotAccess { granted ->
                if (granted == MediaAccess.Denied) {
                    p.autoSyncScreenshots = false
                    App.toast(I18n.t("settings.sync.screenshots_denied"))
                } else {
                    p.autoSyncScreenshots = true
                }
                host.applyServices()
            }
        }
    }
    if (p.autoSyncScreenshots && access == MediaAccess.Partial) {
        Text(
            tr("settings.sync.screenshots_partial"),
            style = MaterialTheme.typography.bodySmall,
            color = LocalExtraColors.current.amber,
        )
        TextButton(onClick = { host.openAppDetails() }) { Text(tr("settings.sync.screenshots_open_permission")) }
    }
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<String?>(null) }
    var release by remember { mutableStateOf<Updater.Release?>(null) }
    var progress by remember { mutableIntStateOf(-1) }
    val p = App.prefs

    Text(tr("app.name"), style = MaterialTheme.typography.headlineSmall)
    Text(tr("settings.about.tagline"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(tr("settings.about.version", "version" to BuildConfig.VERSION_NAME), modifier = Modifier.padding(top = 8.dp))
    Spacer(Modifier.height(12.dp))
    CxButton(onClick = {
        state = I18n.t("settings.about.checking")
        release = null
        scope.launch {
            runCatching { Updater.latest() }
                .onSuccess { r ->
                    if (Updater.isNewer(r)) {
                        release = r
                        state = I18n.t("settings.about.available_msg", "version" to r.version)
                    } else {
                        state = I18n.t("settings.about.up_to_date", "version" to BuildConfig.VERSION_NAME)
                    }
                }
                .onFailure { state = I18n.t("settings.about.failed", "msg" to it.message) }
        }
    }) { Text(tr("settings.about.check_now")) }
    state?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
    release?.let { r ->
        if (r.version == p.ignoredUpdateVersion) return@let
        if (r.notes.isNotBlank()) {
            SectionTitle(tr("settings.about.whats_new"))
            // Release bodies are Markdown: render them (bounded height, scrolls on its own).
            Box(
                Modifier.fillMaxWidth().heightIn(max = 360.dp)
                    .background(LocalCx.current.bgCode, RoundedCornerShape(10.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                MarkdownText(r.notes, fullChangelogLabel = tr("settings.about.full_changelog"))
            }
        }
        if (progress in 0..100) {
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Text(tr("settings.about.downloading", "pct" to progress))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            CxButton(enabled = r.apkUrl != null && progress !in 0..99, onClick = {
                if (!Updater.canInstall(context)) {
                    App.toast(I18n.t("settings.about.install_permission"))
                    Updater.openInstallPermission(context)
                    return@CxButton
                }
                progress = 0
                scope.launch {
                    runCatching { Updater.download(context, r) { pct -> progress = pct } }
                        .onSuccess { f -> progress = 100; Updater.install(context, f) }
                        .onFailure { progress = -1; App.toast(it.message ?: "error") }
                }
            }) { Text(tr("settings.about.download_btn")) }
            TextButton(onClick = { p.ignoredUpdateVersion = r.version; release = null }) { Text(tr("settings.about.ignore_version")) }
        }
        TextButton(onClick = { open(context, r.htmlUrl) }) { Text(tr("settings.about.view_github_release")) }
    }
    SectionTitle(tr("settings.nav.about_updates"))
    TextButton(onClick = { open(context, "https://github.com/${Updater.REPO}") }) { Text(tr("settings.about.repo_btn")) }
    TextButton(onClick = { open(context, "https://github.com/${Updater.REPO}/issues") }) { Text(tr("settings.about.issue_btn")) }
    Text(tr("settings.about.signing_note"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun open(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Suppress("unused")
private val defaultRetention = RetentionPolicy()

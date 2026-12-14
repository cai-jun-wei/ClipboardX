package com.clipboardx.sync

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var checkedOnFocus = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        applyBackgroundService()
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(
                colorScheme = if (dark) {
                    darkColorScheme(primary = Color(0xFF60A5FA))
                } else {
                    lightColorScheme(primary = Color(0xFF3B82F6), background = Color(0xFFF6F7FB))
                },
            ) {
                AppRoot(onPairChanged = {
                    SyncRepository.reconnect()
                    applyBackgroundService()
                })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        SyncRepository.hold("ui")
        checkedOnFocus = false
    }

    override fun onStop() {
        SyncRepository.release("ui")
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 打开 App 时检查剪贴板，有新内容就发送（Android 10+ 获得焦点后才能读）
        if (hasFocus && !checkedOnFocus && SyncRepository.prefs.isPaired && SyncRepository.prefs.autoSendOnOpen) {
            checkedOnFocus = true
            val ctx = this
            kotlinx.coroutines.MainScope().launch {
                SyncRepository.sendClipboard(ctx, onlyIfNew = true)?.let { SyncRepository.toastMain(it) }
            }
        }
    }

    fun applyBackgroundService() {
        val p = SyncRepository.prefs
        if (p.isPaired && p.backgroundSync) SyncService.start(this) else SyncService.stop(this)
    }
}

@Composable
private fun AppRoot(onPairChanged: () -> Unit) {
    val prefs = SyncRepository.prefs
    var paired by remember { mutableStateOf(prefs.isPaired) }
    var showSettings by remember { mutableStateOf(false) }

    when {
        !paired -> PairScreen(onDone = {
            paired = true
            onPairChanged()
        })
        showSettings -> SettingsScreen(
            onBack = { showSettings = false },
            onChanged = onPairChanged,
            onUnpair = {
                prefs.unpair()
                showSettings = false
                paired = false
                onPairChanged()
            },
        )
        else -> HomeScreen(onSettings = { showSettings = true })
    }
}

@Composable
private fun PairScreen(onDone: () -> Unit) {
    val prefs = SyncRepository.prefs
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(prefs.serverUrl) }
    var code by remember { mutableStateOf(prefs.pairCode) }
    var name by remember { mutableStateOf(prefs.deviceName) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Scaffold { pad ->
        Column(
            Modifier
                .padding(pad)
                .padding(24.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            Text("ClipboardX", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                "在电脑和手机之间同步剪贴板。不需要登录，所有设备填同一个匹配码即可。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("中转服务器地址") },
                placeholder = { Text("https://clipboardx-sync.xxx.workers.dev") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = Prefs.normalizeCode(it) },
                    label = { Text("匹配码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        if (server.isBlank()) {
                            error = "请先填写中转服务器地址"
                            return@OutlinedButton
                        }
                        busy = true
                        error = null
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { Api.requestPairCode(server) } }
                            r.onSuccess { code = it }.onFailure { error = "生成失败：${it.message}" }
                            busy = false
                        }
                    },
                ) { Text("生成") }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("本机名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val c = Prefs.normalizeCode(code)
                    when {
                        server.isBlank() -> error = "请先填写中转服务器地址"
                        !Prefs.isValidCode(c) -> error = "匹配码为 6–16 位字母或数字"
                        else -> {
                            busy = true
                            error = null
                            scope.launch {
                                // 先试连一次，地址填错能立刻提示
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { Api(server, c).list(0, 1) }
                                }
                                busy = false
                                ok.onSuccess {
                                    prefs.serverUrl = server
                                    prefs.pairCode = c
                                    prefs.deviceName = name
                                    onDone()
                                }.onFailure { error = "连接失败：${it.message}" }
                            }
                        }
                    }
                },
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("开始同步")
                }
            }
            Text(
                "提示：在电脑端 ClipboardX 的“设置 → 多端同步”里填同样的服务器和匹配码。匹配码就是唯一凭据，不要发给别人。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(onSettings: () -> Unit) {
    val items by SyncRepository.items.collectAsState()
    val status by SyncRepository.status.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("ClipboardX", fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val (color, label) = when (val s = status) {
                                SyncStatus.Connected -> Color(0xFF22C55E) to "已连接"
                                SyncStatus.Connecting -> Color(0xFFF59E0B) to "连接中…"
                                SyncStatus.Disconnected -> Color.Gray to "未连接"
                                is SyncStatus.Error -> Color(0xFFEF4444) to "连接出错：${s.message}"
                            }
                            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "$label · ${SyncRepository.prefs.pairCode}",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { SyncRepository.refresh() } }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    scope.launch {
                        SyncRepository.sendClipboard(ctx, onlyIfNew = false)?.let { SyncRepository.toastMain(it) }
                    }
                },
                icon = { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null) },
                text = { Text("发送剪贴板") },
            )
        },
    ) { pad ->
        if (items.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "还没有记录\n在任意设备复制内容，这里会实时出现",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                Modifier.padding(pad).fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items, key = { it.id }) { item -> ItemCard(item) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemCard(item: SyncItem) {
    val scope = rememberCoroutineScope()
    val mine = item.device == SyncRepository.prefs.deviceId
    var expanded by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { scope.launch { SyncRepository.copyToClipboard(item) } },
                onLongClick = { expanded = !expanded },
            ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (mine) "本机" else item.deviceName.ifBlank { "其他设备" },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (mine) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    DateUtils.getRelativeTimeSpanString(item.createdAt).toString(),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            if (item.isImage) {
                RemoteImage(item)
            } else {
                Text(
                    item.text.orEmpty(),
                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
private fun RemoteImage(item: SyncItem) {
    var bitmap by remember(item.id) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id) {
        val r = runCatching {
            val f = SyncRepository.imageFile(item)
            withContext(Dispatchers.IO) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, opts)
                var sample = 1
                while (opts.outWidth / sample > 1080) sample *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.asImageBitmap()
            }
        }
        bitmap = r.getOrNull()
        failed = bitmap == null
    }
    val b = bitmap
    when {
        b != null -> Image(
            bitmap = b,
            contentDescription = "图片",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        failed -> Text("图片加载失败（可能已从服务器清理）", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        else -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(onBack: () -> Unit, onChanged: () -> Unit, onUnpair: () -> Unit) {
    val prefs = SyncRepository.prefs
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(prefs.deviceName) }
    var autoCopy by remember { mutableStateOf(prefs.autoCopy) }
    var autoSend by remember { mutableStateOf(prefs.autoSendOnOpen) }
    var background by remember { mutableStateOf(prefs.backgroundSync) }
    var confirmClear by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    androidx.activity.compose.BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = {
                        prefs.deviceName = name
                        onBack()
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(horizontal = 16.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            InfoRow("中转服务器", prefs.serverUrl)
            InfoRow("匹配码", prefs.pairCode, mono = true)
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    prefs.deviceName = it
                },
                label = { Text("本机名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            HorizontalDivider()
            SwitchRow("收到后自动复制", "其他设备发来的内容直接写入剪贴板", autoCopy) {
                autoCopy = it
                prefs.autoCopy = it
            }
            SwitchRow("打开 App 时自动发送", "剪贴板里有新内容就自动发出去", autoSend) {
                autoSend = it
                prefs.autoSendOnOpen = it
            }
            SwitchRow("后台保持连接", "常驻通知，App 关闭后也能实时接收", background) {
                background = it
                prefs.backgroundSync = it
                (ctx as? MainActivity)?.applyBackgroundService()
            }
            HorizontalDivider()
            Text(
                "Android 不允许后台读取剪贴板。手机上复制后，用通知栏或快捷设置里的“发送剪贴板”，或在分享菜单选择 ClipboardX。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            TextButton(onClick = { confirmClear = true }) { Text("清空服务器上的记录") }
            TextButton(onClick = onUnpair) {
                Text("解除匹配", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空记录？") },
            text = { Text("会删除这个匹配码下所有设备共享的记录，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        SyncRepository.clearRemote()
                            .onSuccess { SyncRepository.toastMain("已清空") }
                            .onFailure { SyncRepository.toastMain("清空失败：${it.message}") }
                    }
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, mono: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 15.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    }
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

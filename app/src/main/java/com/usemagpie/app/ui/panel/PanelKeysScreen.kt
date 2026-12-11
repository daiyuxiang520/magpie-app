package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.core.PanelApi
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.launch

private val KeysCardShape = RoundedCornerShape(18.dp)

/**
 * 网关密钥原生页 ——「面板真原生化」阶段 3。
 *
 * GET /api/caller-keys 拉列表；行内菜单：重命名 / 启用·停用 / 轮换密钥
 * （rotate 后服务端返回新明文 secret，自动复制到剪贴板并弹一次性展示）。
 * 改动直接走面板后端，与 WebView 面板共用同一份数据。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelKeysScreen(nav: NavController) {
    var resp by remember { mutableStateOf<PanelApi.KeysResp?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    /** rotate 后拿到的新明文密钥，弹窗展示一次（用户复制后关闭）。 */
    var rotatedSecret by remember { mutableStateOf<String?>(null) }
    /** 重命名弹窗的目标 key。 */
    var renameTarget by remember { mutableStateOf<PanelApi.KeyRow?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }

    suspend fun load() {
        loading = true
        error = null
        PanelApi.fetchKeys(nav.context)
            .onSuccess { resp = it }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("网关密钥", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            "${resp?.keys?.size ?: 0} 把 · 与完整面板同一份数据",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { load() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, "刷新")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when {
                loading && resp == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("读取密钥列表…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("密钥列表读取失败", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text("重试") }
                }
                else -> {
                    val keys = resp?.keys.orEmpty()
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(keys, key = { it.id }) { k ->
                            KeyRowView(
                                k,
                                busy = busyKey == k.id,
                                onMenu = { act ->
                                    scope.launch {
                                        when (act) {
                                            "rename" -> { renameTarget = k }
                                            "rotate" -> {
                                                busyKey = k.id
                                                PanelApi.keyAction(nav.context, "rotate-key", k.id)
                                                    .onSuccess { r ->
                                                        r.secret?.let { s ->
                                                            rotatedSecret = s
                                                            clipboard.setText(AnnotatedString(s))
                                                        }
                                                        resp = PanelApi.KeysResp(keys = r.keys)
                                                    }
                                                    .onFailure { error = it.message }
                                                busyKey = null
                                            }
                                            else -> {
                                                busyKey = k.id
                                                PanelApi.keyAction(nav.context, act, k.id)
                                                    .onSuccess { r -> resp = PanelApi.KeysResp(keys = r.keys) }
                                                    .onFailure { error = it.message }
                                                busyKey = null
                                            }
                                        }
                                    }
                                },
                            )
                        }
                        item(key = "footer") { Spacer(Modifier.height(8.dp)) }
                    }
                }
            }
        }
    }

    // rotate 后展示新明文（已复制），确认后关闭
    rotatedSecret?.let { s ->
        AlertDialog(
            onDismissRequest = { rotatedSecret = null },
            title = { Text("密钥已轮换") },
            text = {
                Column {
                    Text("新密钥已复制到剪贴板，只在本次展示：")
                    Spacer(Modifier.height(8.dp))
                    Text(
                        s,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    rotatedSecret = null
                    scope.launch { snackbar.showSnackbar("已复制新密钥") }
                }) { Text("好") }
            },
        )
    }

    // 重命名弹窗
    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名密钥") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("名称") },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && name != target.name,
                    onClick = {
                        val n = name.trim()
                        renameTarget = null
                        scope.launch {
                            busyKey = target.id
                            PanelApi.keyAction(nav.context, "rename-key", target.id, n)
                                .onSuccess { r -> resp = PanelApi.KeysResp(keys = r.keys) }
                                .onFailure { error = it.message }
                            busyKey = null
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun KeyRowView(k: PanelApi.KeyRow, busy: Boolean, onMenu: (String) -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    MagpieCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        k.name.ifBlank { k.id },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (k.lan) {
                        Spacer(Modifier.width(6.dp))
                        BadgeChip("LAN 默认", MaterialTheme.colorScheme.secondaryContainer)
                    }
                    if (k.off) {
                        Spacer(Modifier.width(6.dp))
                        BadgeChip("已停用", MaterialTheme.colorScheme.errorContainer)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    buildString {
                        append(k.masked ?: k.id)
                        append(" · ")
                        append(if (k.models.isEmpty()) "不限模型" else "限 ${k.models.size} 个模型")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.MoreVert, "操作", modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("重命名") },
                            onClick = { menuOpen = false; onMenu("rename") },
                        )
                        if (k.off) {
                            DropdownMenuItem(
                                text = { Text("启用") },
                                onClick = { menuOpen = false; onMenu("on-key") },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("停用") },
                                onClick = { menuOpen = false; onMenu("off-key") },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("轮换密钥") },
                            onClick = { menuOpen = false; onMenu("rotate") },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BadgeChip(text: String, container: androidx.compose.ui.graphics.Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = container) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

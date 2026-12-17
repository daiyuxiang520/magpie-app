package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.ui.res.stringResource
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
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
    /** rotate / 新增后拿到的新明文密钥，弹窗展示一次（用户复制后关闭）。 */
    var rotatedSecret by remember { mutableStateOf<String?>(null) }
    /** 明文弹窗标题（轮换 or 新增）。 */
    var secretTitle by remember { mutableStateOf(AppStrings.g(R.string.panel_keys_rotate_title)) }
    /** 重命名弹窗的目标 key。 */
    var renameTarget by remember { mutableStateOf<PanelApi.KeyRow?>(null) }
    /** 删除确认目标。 */
    var deleteTarget by remember { mutableStateOf<PanelApi.KeyRow?>(null) }
    /** 新增密钥弹窗。 */
    var addOpen by remember { mutableStateOf(false) }
    var addName by remember { mutableStateOf("") }
    var addBusy by remember { mutableStateOf(false) }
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
                        Text(stringResource(R.string.panel_keys_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            stringResource(R.string.panel_keys_sub, resp?.keys?.size ?: 0),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.panel_cd_back))
                    }
                },
                actions = {
                    IconButton(onClick = { addOpen = true }, enabled = !loading) {
                        Icon(Icons.Default.Add, stringResource(R.string.panel_keys_add_cd))
                    }
                    IconButton(onClick = { scope.launch { load() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.panel_cd_refresh))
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
                        Text(stringResource(R.string.panel_keys_loading), style = MaterialTheme.typography.bodySmall)
                    }
                }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.panel_keys_failed), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text(stringResource(R.string.panel_retry)) }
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
                                            "delete" -> { deleteTarget = k }
                                            "rotate" -> {
                                                busyKey = k.id
                                                PanelApi.keyAction(nav.context, "rotate-key", k.id)
                                                    .onSuccess { r ->
                                                        r.secret?.let { s ->
                                                            secretTitle = AppStrings.g(R.string.panel_keys_rotate_title)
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
            title = { Text(secretTitle) },
            text = {
                Column {
                    Text(stringResource(R.string.panel_keys_secret_copied))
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
                    scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.panel_keys_toast_copied)) }
                }) { Text(stringResource(R.string.panel_ok)) }
            },
        )
    }

    // 重命名弹窗
    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.panel_keys_rename_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.panel_name)) },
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
                ) { Text(stringResource(R.string.panel_save)) }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.panel_cancel)) } },
        )
    }

    // 新增密钥弹窗
    if (addOpen) {
        AlertDialog(
            onDismissRequest = { if (!addBusy) addOpen = false },
            title = { Text(stringResource(R.string.panel_keys_add_title)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = addName,
                        onValueChange = { addName = it },
                        singleLine = true,
                        enabled = !addBusy,
                        label = { Text(stringResource(R.string.panel_name)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.panel_keys_add_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !addBusy && addName.isNotBlank(),
                    onClick = {
                        val n = addName.trim()
                        addBusy = true
                        scope.launch {
                            PanelApi.addKey(nav.context, n)
                                .onSuccess { r ->
                                    resp = PanelApi.KeysResp(keys = r.keys)
                                    r.secret?.let { s ->
                                        secretTitle = AppStrings.g(R.string.panel_keys_created_title)
                                        rotatedSecret = s
                                        clipboard.setText(AnnotatedString(s))
                                    }
                                    addOpen = false
                                    addName = ""
                                }
                                .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.panel_keys_toast_add_failed, it.message ?: "")) }
                            addBusy = false
                        }
                    },
                ) { Text(if (addBusy) stringResource(R.string.panel_keys_creating) else stringResource(R.string.panel_keys_create)) }
            },
            dismissButton = { TextButton(enabled = !addBusy, onClick = { addOpen = false }) { Text(stringResource(R.string.panel_cancel)) } },
        )
    }

    // 删除确认
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.panel_keys_delete_title)) },
            text = { Text(stringResource(R.string.panel_keys_delete_msg, target.name.ifBlank { target.id })) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    busyKey = target.id
                    scope.launch {
                        PanelApi.removeKey(nav.context, target.id)
                            .onSuccess { r -> resp = PanelApi.KeysResp(keys = r.keys) }
                            .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.panel_keys_toast_delete_failed, it.message ?: "")) }
                        busyKey = null
                    }
                }) { Text(stringResource(R.string.panel_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.panel_cancel)) } },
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
                        BadgeChip(stringResource(R.string.panel_keys_badge_lan), MaterialTheme.colorScheme.secondaryContainer)
                    }
                    if (k.off) {
                        Spacer(Modifier.width(6.dp))
                        BadgeChip(stringResource(R.string.panel_status_disabled), MaterialTheme.colorScheme.errorContainer)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    (k.masked ?: k.id) + " · " + (if (k.models.isEmpty()) stringResource(R.string.panel_keys_models_all) else stringResource(R.string.panel_keys_models_limited, k.models.size)),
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
                        Icon(Icons.Default.MoreVert, stringResource(R.string.panel_cd_actions), modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.panel_keys_menu_rename)) },
                            onClick = { menuOpen = false; onMenu("rename") },
                        )
                        if (k.off) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.panel_keys_menu_enable)) },
                                onClick = { menuOpen = false; onMenu("on-key") },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.panel_keys_menu_disable)) },
                                onClick = { menuOpen = false; onMenu("off-key") },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.panel_keys_menu_rotate)) },
                            onClick = { menuOpen = false; onMenu("rotate") },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.panel_delete), color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; onMenu("delete") },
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

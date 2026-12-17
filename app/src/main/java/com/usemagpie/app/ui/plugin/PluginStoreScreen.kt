package com.usemagpie.app.ui.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.PluginApi
import com.usemagpie.app.ui.theme.CardGap
import com.usemagpie.app.ui.theme.CardPad
import com.usemagpie.app.ui.theme.CardPadH
import com.usemagpie.app.ui.theme.MagpieCard
import com.usemagpie.app.ui.theme.PagePad
import kotlinx.coroutines.launch

/**
 * 插件中心（A1）——真实 list / add / remove / 启停。
 *
 * 与 WebView 面板共用同一份 plugins.json（GET /api/plugins、POST /api/plugins/{op}）。
 * 装插件会调 magpie 的插件宿主：首次要下载 Bun（可能几分钟）；轻量包没有 Bun 宿主，
 * 装了也不生效——页面会按 resp.bun 明确提示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginStoreScreen(nav: NavController) {
    var resp by remember { mutableStateOf<PluginApi.Resp?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busySpec by remember { mutableStateOf<String?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var addSpec by remember { mutableStateOf("") }
    var addBusy by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<PluginApi.Entry?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    suspend fun load() {
        loading = true
        error = null
        PluginApi.fetch(nav.context)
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
                        Text(stringResource(R.string.usage_plugin_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            stringResource(R.string.usage_plugin_subtitle, resp?.plugins?.size ?: 0),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.usage_common_back))
                    }
                },
                actions = {
                    IconButton(onClick = { showAdd = true }, enabled = !loading) {
                        Icon(Icons.Default.Add, stringResource(R.string.usage_plugin_install))
                    }
                    IconButton(onClick = { scope.launch { load() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.usage_common_refresh))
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
                        Text(stringResource(R.string.usage_plugin_loading), style = MaterialTheme.typography.bodySmall)
                    }
                }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.usage_plugin_load_failed), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(error ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text(stringResource(R.string.usage_common_retry)) }
                }
                else -> {
                    val r = resp
                    val plugins = r?.plugins.orEmpty()
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = PagePad, vertical = CardPad),
                        verticalArrangement = Arrangement.spacedBy(CardGap),
                    ) {
                        item(key = "perms") {
                            MagpieCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(CardPadH, CardPad)) {
                                    Text(
                                        stringResource(R.string.plugin_permissions_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "· " + stringResource(R.string.plugin_permissions_can_config),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "· " + stringResource(R.string.plugin_permissions_can_network),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "· " + stringResource(R.string.plugin_permissions_can_credentials),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "· " + stringResource(R.string.plugin_permissions_can_tools),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        stringResource(R.string.plugin_permissions_warning),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                        if (r != null && !r.bun) {
                            item(key = "bunwarn") {
                                MagpieCard(Modifier.fillMaxWidth(), container = MaterialTheme.colorScheme.errorContainer) {
                                    Text(
                                        stringResource(R.string.usage_plugin_bun_warn),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(CardPadH, CardPad),
                                    )
                                }
                            }
                        }
                        if (r?.error != null) {
                            item(key = "err") {
                                MagpieCard(Modifier.fillMaxWidth(), container = MaterialTheme.colorScheme.errorContainer) {
                                    Text(
                                        stringResource(R.string.usage_plugin_host_error, r.error ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(CardPadH, CardPad),
                                    )
                                }
                            }
                        }
                        if (plugins.isEmpty()) {
                            item(key = "empty") {
                                MagpieCard(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(CardPadH, CardPad)) {
                                        Text(stringResource(R.string.usage_plugin_empty_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            stringResource(R.string.usage_plugin_empty_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        items(plugins.size) { i ->
                            val p = plugins[i]
                            PluginCard(
                                p = p,
                                busy = busySpec == p.spec,
                                onToggle = {
                                    busySpec = p.spec
                                    scope.launch {
                                        PluginApi.op(nav.context, "off", p.spec, off = !p.off)
                                            .onSuccess { resp = it }
                                            .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.usage_plugin_op_failed, it.message ?: "")) }
                                        busySpec = null
                                    }
                                },
                                onRemove = { removeTarget = p },
                            )
                        }
                        item(key = "footer") { Spacer(Modifier.height(8.dp)) }
                    }
                }
            }
        }
    }

    // 安装弹窗
    if (showAdd) {
        AlertDialog(
            onDismissRequest = { if (!addBusy) showAdd = false },
            title = { Text(stringResource(R.string.usage_plugin_install)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = addSpec,
                        onValueChange = { addSpec = it },
                        singleLine = true,
                        enabled = !addBusy,
                        label = { Text(stringResource(R.string.usage_plugin_spec_label)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (addBusy) {
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.usage_plugin_installing_hint), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !addBusy && addSpec.isNotBlank(),
                    onClick = {
                        val spec = addSpec.trim()
                        addBusy = true
                        scope.launch {
                            PluginApi.op(nav.context, "add", spec)
                                .onSuccess { resp = it; showAdd = false; addSpec = ""; snackbar.showSnackbar(AppStrings.g(R.string.usage_plugin_install_submitted)) }
                                .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.usage_plugin_install_failed, it.message ?: "")) }
                            addBusy = false
                        }
                    },
                ) { Text(stringResource(if (addBusy) R.string.usage_plugin_installing else R.string.usage_plugin_install_btn)) }
            },
            dismissButton = { TextButton(enabled = !addBusy, onClick = { showAdd = false }) { Text(stringResource(R.string.usage_common_cancel)) } },
        )
    }

    // 卸载确认
    removeTarget?.let { p ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text(stringResource(R.string.usage_plugin_uninstall_title)) },
            text = { Text(stringResource(R.string.usage_plugin_uninstall_msg, p.title, p.spec)) },
            confirmButton = {
                TextButton(onClick = {
                    removeTarget = null
                    busySpec = p.spec
                    scope.launch {
                        PluginApi.op(nav.context, "remove", p.spec)
                            .onSuccess { resp = it }
                            .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.usage_plugin_uninstall_failed, it.message ?: "")) }
                        busySpec = null
                    }
                }) { Text(stringResource(R.string.usage_plugin_uninstall), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text(stringResource(R.string.usage_common_cancel)) } },
        )
    }
}

@Composable
private fun PluginCard(
    p: PluginApi.Entry,
    busy: Boolean,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(CardPadH, CardPad)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        p.title.trim().take(1).uppercase().ifBlank { "?" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val ver = p.version?.takeIf { it.isNotBlank() }
                    Text(
                        buildString {
                            if (ver != null) append("v").append(ver).append(" · ")
                            append(p.spec)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (p.off) BadgeChip(stringResource(R.string.usage_plugin_badge_disabled), warn = true)
            }

            if (p.providers.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.usage_plugin_logged_in, p.providers.joinToString("、")),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            p.error?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(6.dp))
                Text("⚠ $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    OutlinedButton(onClick = onToggle, shape = RoundedCornerShape(10.dp), modifier = Modifier.height(38.dp)) {
                        Text(stringResource(if (p.off) R.string.usage_plugin_enable else R.string.usage_plugin_disable))
                    }
                    TextButton(onClick = onRemove, modifier = Modifier.height(38.dp)) {
                        Text(stringResource(R.string.usage_plugin_uninstall), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun BadgeChip(text: String, warn: Boolean) {
    val bg = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 7.dp, vertical = 2.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = fg, maxLines = 1)
    }
}

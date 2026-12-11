package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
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
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.usemagpie.app.core.PanelApi
import kotlinx.coroutines.launch

private val CardShape = RoundedCornerShape(18.dp)

/**
 * 面板原生概览页 ——「面板真原生化」阶段 1。
 *
 * 数据来自 PanelApi（GET /api/state?k=），不走 WebView。
 * 现在只展示概览：服务模型数、agent 列表（已接入徽章 + 模型数）、提示行。
 * 完整功能（密钥/路由/设置修改）仍在 WebView 版面板，从这里一键可达。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelOverviewScreen(nav: NavController) {
    var state by remember { mutableStateOf<PanelApi.State?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    /** 正在执行操作的 agent id（行上转圈，防连点）。 */
    var busyAgent by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        loading = true
        error = null
        PanelApi.fetchState(nav.context)
            .onSuccess { state = it }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("面板", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            state?.gateway ?: "本地服务",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading && state == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("读取面板状态…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                return@Column
            }

            error?.let { msg ->
                ErrorCard(msg, onRetry = { scope.launch { load() } }, onOpenWeb = { nav.navigate("panel") })
                return@Column
            }

            val s = state ?: return@Column
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "summary") { SummaryCard(s) }
                s.notice?.takeIf { it.isNotBlank() }?.let { n ->
                    item(key = "notice") { NoticeCard(n) }
                }
                item(key = "agentsTitle") {
                    Text(
                        "接入的 Agent（${s.agents.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(s.agents, key = { it.id.ifBlank { it.name } }) { a ->
                    AgentRow(
                        a,
                        busy = busyAgent == a.id,
                        onAction = { act ->
                            scope.launch {
                                busyAgent = a.id
                                PanelApi.agentAction(nav.context, act, a.id)
                                    .onSuccess { state = it }
                                    .onFailure { error = it.message ?: it.javaClass.simpleName }
                                busyAgent = null
                            }
                        },
                    )
                }
                item(key = "openWeb") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { nav.navigate("panelKeys") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("密钥") }
                        OutlinedButton(
                            onClick = { nav.navigate("panelProviders") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("供应商") }
                        OutlinedButton(
                            onClick = { nav.navigate("panel") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("完整面板") }
                    }
                }
                item(key = "footerSpace") { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun SummaryCard(s: PanelApi.State) {
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SummaryCell("服务模型", s.served.toString(), Modifier.weight(1f))
            SummaryCell("Agent", s.agents.size.toString(), Modifier.weight(1f))
            SummaryCell("请求方", s.clients.size.toString(), Modifier.weight(1f))
        }
    }
}

@Composable
private fun SummaryCell(label: String, value: String, mod: Modifier) {
    Column(mod, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun NoticeCard(text: String) {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun AgentRow(a: PanelApi.Agent, busy: Boolean, onAction: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        a.name.ifBlank { a.id },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (a.wired) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                "已接入",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                val sub = buildString {
                    if (a.cliMissing) append("CLI 未安装")
                    else a.source?.takeIf { it.isNotBlank() }?.let { append("未接入 · $it") }
                    if (a.stale > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("残留进程 ${a.stale}")
                    }
                    if (isEmpty()) append("模型 ${a.models?.shown ?: 0}")
                }
                Text(
                    sub,
                    style = MaterialTheme.typography.labelSmall,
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
                        if (a.wired) {
                            DropdownMenuItem(
                                text = { Text("断开接入") },
                                onClick = { menuOpen = false; onAction("disconnect") },
                            )
                        } else if (!a.cliMissing) {
                            DropdownMenuItem(
                                text = { Text("接入 magpie") },
                                onClick = { menuOpen = false; onAction("connect") },
                            )
                        }
                        a.command?.takeIf { it.isNotBlank() }?.let { cmd ->
                            DropdownMenuItem(
                                text = { Text("复制启动命令") },
                                onClick = {
                                    menuOpen = false
                                    clipboard.setText(AnnotatedString(cmd))
                                },
                            )
                        }
                        if (a.stale > 0) {
                            DropdownMenuItem(
                                text = { Text("重写配置（reapply）") },
                                onClick = { menuOpen = false; onAction("reapply") },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            Text(
                "${a.models?.shown ?: 0} 模型",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ErrorCard(msg: String, onRetry: () -> Unit, onOpenWeb: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.ErrorOutline, null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(30.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text("面板状态读取失败", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenWeb) { Text("用 WebView 面板") }
            Button(onClick = onRetry) { Text("重试") }
        }
    }
}

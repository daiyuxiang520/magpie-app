package com.usemagpie.app.ui.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.ui.theme.CardGap
import com.usemagpie.app.ui.theme.CardPad
import com.usemagpie.app.ui.theme.CardPadH
import com.usemagpie.app.ui.theme.MagpieCard
import com.usemagpie.app.ui.theme.PagePad
import kotlinx.coroutines.delay

/**
 * 插件安装确认（原生）。
 *
 * 为什么要这个页面：面板里的插件安装是 WebView 弹层，文案把「已接入」（完成态）印在
 * 动作按钮上，用户会以为已经装好了；而且对「自动写入网关配置」这种改环境的操作，
 * 完全没有风险说明和撤销路径。这里用原生页把三件事讲清楚：
 *   1) 来源与是否官方（非官方的必须一眼可见）
 *   2) 它到底会做什么（能力清单）
 *   3) 有什么风险、怎么卸载
 *
 * 注意：这一版是**界面预览**，不真的调用 `magpie plugin add`。
 * 真装需要标准包（带 libmagpiebun.so），轻量包已经关掉了插件宿主。
 */

private enum class PluginState { NONE, INSTALLING, INSTALLED }

private data class Capability(val label: String, val detail: String)

private data class PluginItem(
    val id: String,
    val name: String,
    val version: String,
    val source: String,
    val official: Boolean,
    val needsBun: Boolean,
    val summary: String,
    val capabilities: List<Capability>,
    /** 非空表示必须显示的风险提示（原话，不改写）。 */
    val warning: String?,
    val uninstallNote: String,
)

private val PHANTHYCODE = PluginItem(
    id = "magpie-phanthycode",
    name = "magpie-phanthycode",
    version = "v1.4.2",
    source = "Magpie Eggs",
    official = false,
    needsBun = true,
    summary = "把 PhanthyCode（code.phanthy.com）的模型接进 magpie 网关，接好后任何走网关的 Agent 都能用它的模型。",
    capabilities = listOf(
        Capability("协议适配", "自动映射 OpenAI / Anthropic 本地端口"),
        Capability("附带功能", "OAuth 登录 · 模型目录 · 积分 · 签到"),
        Capability("配置方式", "免命令行，自动写入 Magpie 网关配置"),
    ),
    warning = "非官方插件。作者原话：使用第三方客户端 / 反代会触发服务端风控，账号可能被禁用或封禁；" +
        "风控问题尚未解决，插件无法解封，请勿在重要账号上使用。",
    uninstallNote = "可随时在「插件 → 已安装」里卸载，网关配置会自动还原。",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginStoreScreen(nav: NavController) {
    val plugins = remember { listOf(PHANTHYCODE) }
    // 按插件 id 记状态。演示用，进程内有效。
    val states = remember { mutableStateMapOf<String, PluginState>() }
    var sheetFor by remember { mutableStateOf<PluginItem?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var installingId by remember { mutableStateOf<String?>(null) }

    // 模拟安装：3 秒进度条 → 已接入。真装要调 magpie CLI，这里只做界面效果。
    LaunchedEffect(installingId) {
        val id = installingId ?: return@LaunchedEffect
        progress = 0f
        for (i in 1..30) {
            delay(100)
            progress = i / 30f
        }
        states[id] = PluginState.INSTALLED
        installingId = null
        progress = 0f
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("插件", fontWeight = FontWeight.SemiBold)
                        Text(
                            "安装前看清来源与风险",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = PagePad, vertical = CardPad),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            item {
                MagpieCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(CardPadH, CardPad), verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "这一页是界面预览：真实的插件安装会调用 magpie 的插件命令行，需要标准包（带 Bun 运行时）。轻量包已关闭插件宿主，装了也不会生效。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            items(plugins.size) { idx ->
                val p = plugins[idx]
                val st = states[p.id] ?: PluginState.NONE
                PluginCard(
                    p = p,
                    state = st,
                    progress = if (installingId == p.id) progress else 0f,
                    onInstall = {
                        if (st == PluginState.NONE) sheetFor = p
                    },
                    onUninstall = {
                        states[p.id] = PluginState.NONE
                    },
                )
            }

            item {
                Text(
                    "插件由第三方提供，装上之后它会读写你的网关配置。来源不明或要求登录账号的插件，先用小号试。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp),
                )
            }
        }
    }

    // ── 安装确认弹层 ──
    val target = sheetFor
    if (target != null) {
        ModalBottomSheet(
            onDismissRequest = { sheetFor = null },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            InstallConfirm(
                p = target,
                onCancel = { sheetFor = null },
                onConfirm = {
                    sheetFor = null
                    states[target.id] = PluginState.INSTALLING
                    installingId = target.id
                },
            )
        }
    }
}

@Composable
private fun PluginCard(
    p: PluginItem,
    state: PluginState,
    progress: Float,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(CardPadH, CardPad)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        p.name.trim().take(1).uppercase().ifBlank { "?" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        p.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${p.version} · 来源 ${p.source}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state == PluginState.INSTALLED) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "已接入",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Badge(
                    text = if (p.official) "官方" else "非官方",
                    warn = !p.official,
                )
                if (p.needsBun) Badge(text = "需 Bun", warn = false)
            }

            Spacer(Modifier.height(8.dp))
            Text(
                p.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            if (state == PluginState.INSTALLING) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "正在接入… ${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Bar(progress)
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state == PluginState.NONE) {
                    Button(
                        onClick = onInstall,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(40.dp),
                    ) { Text("确认接入") }
                } else if (state == PluginState.INSTALLED) {
                    OutlinedButton(
                        onClick = onUninstall,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(40.dp),
                    ) { Text("卸载") }
                    Text(
                        "配置已还原",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }
        }
    }
}

@Composable
private fun InstallConfirm(p: PluginItem, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = PagePad).padding(bottom = 20.dp)) {
        Text(
            "插件安装确认",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    p.name.trim().take(1).uppercase(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    p.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${p.version} · 来源 ${p.source}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Badge(text = if (p.official) "官方" else "非官方", warn = !p.official)
                    if (p.needsBun) Badge(text = "需 Bun", warn = false)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        p.capabilities.forEach { c ->
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.padding(top = 6.dp).size(5.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        c.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        c.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        if (p.warning != null) {
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    p.warning,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            p.uninstallNote,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onCancel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(46.dp),
            ) { Text("取消") }
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(46.dp),
            ) { Text("确认接入") }
        }
    }
}

@Composable
private fun Badge(text: String, warn: Boolean) {
    val bg = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = fg, maxLines = 1)
    }
}

/** 手画进度条：仓库约定不用 LinearProgressIndicator。 */
@Composable
private fun Bar(fraction: Float) {
    val f = fraction.coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(f)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

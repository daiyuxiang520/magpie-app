package com.usemagpie.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usemagpie.app.ui.theme.MagpieStatus
import kotlinx.coroutines.launch

/** Agent 接入密钥：任何兼容 OpenAI 接口的客户端都能用。 */
@Composable
internal fun GatewayKeySection(
    vm: SettingsViewModel,
    savedKey: String,
    gatewayPort: Int,
    snackbar: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val ctx = LocalContext.current
    val keys by vm.keys.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val result by vm.testResult.collectAsStateWithLifecycle()
    var input by remember(savedKey) { mutableStateOf(savedKey) }

    SectionCard(icon = Icons.Default.Key, title = "Agent 接入") {
        Text(
            "任何兼容 OpenAI 接口的客户端都能接入：DSH Go、Claude Code、Codex、Cursor、Cline、Chatbox 等。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "magpie 只认它自己开的密钥：面板 → 网关(Gateway) → 新建密钥，然后回来刷新。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (keys.isNotEmpty()) {
            keys.forEach { k ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                k.name,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                mask(k.secret),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = {
                            copyTo(ctx, k.secret); scope.launch { snackbar.showSnackbar("已复制 ${k.name}") }
                        }, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.ContentCopy, "复制", Modifier.size(16.dp)) }
                        TextButton(onClick = { vm.setGatewayKey(k.secret); input = k.secret }) {
                            Text("使用", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.refreshKeys() }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text("刷新", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(onClick = { vm.useFirstKey(); vm.refreshKeys() }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text("填入第一条", style = MaterialTheme.typography.labelMedium)
            }
        }

        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("网关密钥", style = MaterialTheme.typography.labelSmall) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    vm.setGatewayKey(input)
                    scope.launch { snackbar.showSnackbar("已保存，重启网关后生效") }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text("保存", style = MaterialTheme.typography.labelMedium) }
            OutlinedButton(
                onClick = { vm.testKey(input.ifBlank { savedKey }) },
                enabled = !testing,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (testing) "测试中…" else "测试连接", style = MaterialTheme.typography.labelMedium) }
        }
        result?.let { r ->
            Text(
                if (r.ok) "连接正常 · ${r.message}" else "连接失败 · ${r.message}",
                style = MaterialTheme.typography.labelSmall,
                color = if (r.ok) MagpieStatus.success else MaterialTheme.colorScheme.error,
            )
        }
        Text(
            "http://${com.usemagpie.app.core.GatewayKeys.localIPv4() ?: "<手机IP>"}:$gatewayPort/v1",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 版本更新（更新源固定内置）。 */
@Composable
internal fun VersionSection(
    vm: SettingsViewModel,
    snackbar: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val update by vm.update.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    // 构建时没注入更新源（BuildConfig.FEED_URL 为空）时，检查更新永远失败：
    // 不显示按钮、不显示「检查失败：未配置更新源」，只留一行说明。
    // 判断源与首页保持一致（都用 Settings.feedUrl，它默认等于 BuildConfig.FEED_URL，
    // 用户若自定义过也是同一个值），避免首页显示按钮、设置页却隐藏这种漂移。
    val feedUrl = com.usemagpie.app.core.Settings.get(LocalContext.current)
        .state.collectAsStateWithLifecycle().value.feedUrl
    val hasFeed = feedUrl.isNotBlank()

    SectionCard(icon = Icons.Default.SystemUpdate, title = "版本") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "v${vm.installedName} (${vm.installedCode})",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val u = update
            val (txt, color) = when {
                checking -> "检查中…" to MaterialTheme.colorScheme.onSurfaceVariant
                u == null -> "未检查" to MaterialTheme.colorScheme.onSurfaceVariant
                !u.ok -> if (hasFeed) "失败" to MaterialTheme.colorScheme.error
                         else "—" to MaterialTheme.colorScheme.onSurfaceVariant
                u.hasUpdate -> "有新版本" to MaterialTheme.colorScheme.primary
                else -> "已最新" to MagpieStatus.success
            }
            Text(txt, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
        }
        val u = update
        if (u != null && u.ok && u.hasUpdate) {
            Text(
                "新版本 ${u.feed?.versionName ?: ""}，去首页点「立即更新」",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (u != null && !u.ok && hasFeed) {
            Text(
                "检查失败：${u.error ?: "未知"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasFeed) {
            OutlinedButton(
                onClick = { vm.checkNow() },
                enabled = !checking,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (checking) "检查中…" else "检查更新", style = MaterialTheme.typography.labelMedium) }
        } else {
            Text(
                "此构建未内置更新源，不检查版本更新",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 网关二进制单独更新。 */
@Composable
internal fun GatewayUpdateSection(
    vm: SettingsViewModel,
    snackbar: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val ctx = LocalContext.current
    val check by vm.gwCheck.collectAsStateWithLifecycle()
    val checking by vm.gwChecking.collectAsStateWithLifecycle()
    val progress by vm.gwProgress.collectAsStateWithLifecycle()
    val error by vm.gwError.collectAsStateWithLifecycle()
    val staged = remember(check) { com.usemagpie.app.core.GatewayUpdater.stagedVersion(ctx) }

    SectionCard(icon = Icons.Default.Memory, title = "网关二进制") {
        Text(
            "只替换 magpie 程序本体，不重装 App。切换后自动重启网关，出问题可回退内置版本。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.fillMaxWidth()) {
            Text(
                "当前 ${check?.current?.ifBlank { "—" } ?: "—"}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val rel = check?.release
            if (rel != null) {
                Text(
                    "最新 ${rel.version}" + if (check?.hasUpdate == true) " · 可更新" else " · 已最新",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (check?.hasUpdate == true) MaterialTheme.colorScheme.primary else MagpieStatus.success,
                )
            }
            if (staged.isNotBlank()) {
                Text(
                    "已下载 $staged",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val p = progress
        if (p != null) {
            LinearProgressIndicator(
                progress = { p.coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
            Text("下载中 $p%", style = MaterialTheme.typography.labelSmall)
        }
        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.checkGateway() },
                enabled = !checking && p == null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (checking) "检查中…" else "检查", style = MaterialTheme.typography.labelMedium) }
            Button(
                onClick = { vm.updateGateway(); scope.launch { snackbar.showSnackbar("下载完成后自动重启网关") } },
                enabled = check?.hasUpdate == true && p == null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (p != null) "下载中…" else "更新", style = MaterialTheme.typography.labelMedium) }
        }
        if (staged.isNotBlank()) {
            TextButton(onClick = {
                vm.revertGateway(); scope.launch { snackbar.showSnackbar("已回到内置网关") }
            }) { Text("回退内置版本", style = MaterialTheme.typography.labelMedium) }
        }
    }
}

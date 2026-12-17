package com.usemagpie.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usemagpie.app.BuildConfig
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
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

    SectionCard(icon = Icons.Default.Key, title = stringResource(R.string.gateway_agent_title)) {
        Text(
            stringResource(R.string.gateway_clients_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_gateway_own_keys_hint),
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
                            copyTo(ctx, k.secret); scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_key_copied, k.name)) }
                        }, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.ContentCopy, stringResource(R.string.settings_copy), Modifier.size(16.dp)) }
                        TextButton(onClick = { vm.setGatewayKey(k.secret); input = k.secret }) {
                            Text(stringResource(R.string.settings_gateway_use), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.refreshKeys() }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_gateway_refresh), style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(onClick = { vm.useFirstKey(); vm.refreshKeys() }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_gateway_fill_first), style = MaterialTheme.typography.labelMedium)
            }
        }

        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(stringResource(R.string.settings_gateway_key_label), style = MaterialTheme.typography.labelSmall) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    vm.setGatewayKey(input)
                    scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_gateway_key_saved)) }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.settings_save), style = MaterialTheme.typography.labelMedium) }
            OutlinedButton(
                onClick = { vm.testKey(input.ifBlank { savedKey }) },
                enabled = !testing,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (testing) stringResource(R.string.settings_gateway_testing) else stringResource(R.string.settings_gateway_test), style = MaterialTheme.typography.labelMedium) }
        }
        result?.let { r ->
            Text(
                if (r.ok) stringResource(R.string.settings_gateway_test_ok, r.message) else stringResource(R.string.settings_gateway_test_fail, r.message),
                style = MaterialTheme.typography.labelSmall,
                color = if (r.ok) MagpieStatus.success else MaterialTheme.colorScheme.error,
            )
        }
        Text(
            "http://" + (com.usemagpie.app.core.GatewayKeys.localIPv4() ?: stringResource(R.string.settings_gateway_ip_placeholder)) + ":$gatewayPort/v1",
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

    SectionCard(icon = Icons.Default.SystemUpdate, title = stringResource(R.string.settings_section_version)) {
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
                checking -> stringResource(R.string.settings_version_checking) to MaterialTheme.colorScheme.onSurfaceVariant
                u == null -> stringResource(R.string.settings_version_unchecked) to MaterialTheme.colorScheme.onSurfaceVariant
                !u.ok -> if (hasFeed) stringResource(R.string.settings_version_failed) to MaterialTheme.colorScheme.error
                         else "—" to MaterialTheme.colorScheme.onSurfaceVariant
                u.hasUpdate -> stringResource(R.string.settings_version_has_update) to MaterialTheme.colorScheme.primary
                else -> stringResource(R.string.settings_version_latest) to MagpieStatus.success
            }
            Text(txt, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
        }
        // App 版本与内置网关版本分开显示（App 自有版本语义后，二者解耦）
        Text(
            stringResource(R.string.settings_version_builtin_gateway, BuildConfig.GATEWAY_VERSION),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val u = update
        if (u != null && u.ok && u.hasUpdate) {
            Text(
                stringResource(R.string.settings_version_new_available, u.feed?.versionName ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (u != null && !u.ok && hasFeed) {
            Text(
                stringResource(R.string.settings_version_check_fail, u.error ?: stringResource(R.string.settings_unknown)),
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
            ) { Text(if (checking) stringResource(R.string.settings_version_checking) else stringResource(R.string.home_check_update), style = MaterialTheme.typography.labelMedium) }
        } else {
            Text(
                stringResource(R.string.settings_version_no_feed),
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
    val importPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importGateway(uri)
    }

    SectionCard(icon = Icons.Default.Memory, title = stringResource(R.string.settings_section_gateway_bin)) {
        Text(
            stringResource(R.string.settings_gw_bin_desc),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.settings_gw_bin_current, check?.current?.ifBlank { "—" } ?: "—"),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val rel = check?.release
            if (rel != null) {
                Text(
                    stringResource(R.string.settings_gw_bin_latest, rel.version) + if (check?.hasUpdate == true) stringResource(R.string.settings_gw_bin_updatable) else stringResource(R.string.settings_gw_bin_latest_suffix),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (check?.hasUpdate == true) MaterialTheme.colorScheme.primary else MagpieStatus.success,
                )
            }
            if (staged.isNotBlank()) {
                Text(
                    stringResource(R.string.settings_gw_bin_downloaded, staged),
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
            Text(stringResource(R.string.settings_gw_bin_downloading, p), style = MaterialTheme.typography.labelSmall)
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
            ) { Text(if (checking) stringResource(R.string.settings_version_checking) else stringResource(R.string.settings_gw_bin_check), style = MaterialTheme.typography.labelMedium) }
            Button(
                onClick = { vm.updateGateway(); scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_gw_update_started)) } },
                enabled = check?.hasUpdate == true && p == null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (p != null) stringResource(R.string.settings_gw_bin_downloading_label) else stringResource(R.string.settings_gw_bin_update), style = MaterialTheme.typography.labelMedium) }
        }
        if (staged.isNotBlank()) {
            TextButton(onClick = {
                vm.revertGateway(); scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_gw_reverted)) }
            }) { Text(stringResource(R.string.settings_gw_bin_revert), style = MaterialTheme.typography.labelMedium) }
        }
        // 无需代理：把已在手机里的 magpie 二进制（如从电脑拷来的 v0.1.6462）导入并启用。
        TextButton(onClick = { importPick.launch(arrayOf("*/*")) }) {
            Text(stringResource(R.string.settings_gw_import_local), style = MaterialTheme.typography.labelMedium)
        }
    }
}

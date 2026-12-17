package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.ProviderApi
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 宽屏（平板/折叠屏）供应商页右栏的内嵌详情。
 *
 * 与 [PanelProviderEditScreen] 的核心操作保持一致：显示 name/host/preset/状态，
 * 提供启用/停用（[ProviderApi.setOn]）、连通性测试（[ProviderApi.test]，结果以文本内联展示）、
 * 删除（[ProviderApi.delete] + 二次确认）。
 *
 * 本 composable 不做「新增 / 改名称·Key·URL」——那些仍归「完整面板」。
 * 删除成功后回调 [onChanged]，由列表页重新拉取以刷新左栏并回落选中项。
 *
 * 注意：本文件私有地复制了 edit 页的若干小组件（InfoLine / StatusBadge / flattenTest），
 * 因为 edit 页里它们是 `private`，跨文件不可见，且本轮不允许改动 edit 页文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderInlineDetail(
    provider: ProviderApi.P,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<List<String>?>(null) }
    var testErr by remember { mutableStateOf<String?>(null) }

    // 切换到别的供应商时清掉上一家的测试结果与确认态。
    LaunchedEffect(provider.id) {
        testResult = null
        testErr = null
        confirmDelete = false
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            MagpieCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            provider.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        InlineStatusBadge(
                            if (provider.off) stringResource(R.string.panel_status_disabled) else if (provider.ready) stringResource(R.string.panel_status_ready) else stringResource(R.string.panel_status_not_ready),
                            provider.off,
                            provider.ready,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    InlineInfoLine("ID", provider.id)
                    val hostText = if (provider.host.isBlank()) stringResource(R.string.panel_no_host) else provider.host
                    InlineInfoLine(stringResource(R.string.panel_addr_label), hostText)
                    if (provider.preset.isNotBlank()) InlineInfoLine(stringResource(R.string.panel_preset_label), provider.preset)
                    provider.billingKind?.takeIf { it.isNotBlank() }?.let { InlineInfoLine(stringResource(R.string.panel_billing_label), it) }
                }
            }

            Spacer(Modifier.height(14.dp))
            Button(
                onClick = {
                    val target = !provider.off
                    busy = true
                    scope.launch {
                        ProviderApi.setOn(ctx, provider.id, !target)
                            .onSuccess {
                                snackbar.showSnackbar(if (target) AppStrings.g(R.string.panel_status_disabled) else AppStrings.g(R.string.panel_provider_toast_enabled))
                                onChanged()
                            }
                            .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.panel_provider_toast_action_failed, it.message ?: "")) }
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) { Text(if (provider.off) stringResource(R.string.panel_provider_enable) else stringResource(R.string.panel_provider_disable)) }

            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    busy = true
                    testErr = null
                    testResult = null
                    scope.launch {
                        ProviderApi.test(ctx, provider.id)
                            .onSuccess { testResult = flattenTestInline(it) }
                            .onFailure { testErr = it.message ?: it.javaClass.simpleName }
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) { Text(if (busy) stringResource(R.string.panel_provider_processing) else stringResource(R.string.panel_provider_test)) }

            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { confirmDelete = true },
                enabled = !busy,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) { Text(stringResource(R.string.panel_provider_delete)) }

            // 连通性测试结果：内联文本展示，不做弹窗（右栏本身就是详情区）。
            if (testResult != null || testErr != null) {
                Spacer(Modifier.height(14.dp))
                MagpieCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            stringResource(R.string.panel_provider_test),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        if (testErr != null) {
                            Text(
                                testErr!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            val rows = testResult.orEmpty()
                            if (rows.isEmpty()) {
                                Text(stringResource(R.string.panel_provider_no_result), style = MaterialTheme.typography.bodySmall)
                            } else {
                                rows.forEach { line ->
                                    Text(
                                        line,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.padding(vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.panel_provider_edit_footer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.panel_provider_delete_title)) },
            text = { Text(stringResource(R.string.panel_provider_delete_msg, provider.title)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    busy = true
                    scope.launch {
                        ProviderApi.delete(ctx, provider.id)
                            .onSuccess {
                                snackbar.showSnackbar(AppStrings.g(R.string.panel_provider_toast_deleted))
                                onChanged()
                            }
                            .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.panel_provider_toast_delete_failed, it.message ?: "")) }
                        busy = false
                    }
                }) { Text(stringResource(R.string.panel_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.panel_cancel)) } },
        )
    }
}

@Composable
private fun InlineInfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InlineStatusBadge(text: String, off: Boolean, ready: Boolean) {
    val bg = when {
        off -> MaterialTheme.colorScheme.errorContainer
        ready -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(shape = RoundedCornerShape(6.dp), color = bg) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

/** 把 /api/provider/test 的 {results:[{model,protocol,ok,status,ms,error,base,…}]} 拍平成可读行。 */
private fun flattenTestInline(obj: JsonObject): List<String> {
    val arr = runCatching { obj["results"]?.jsonArray }.getOrNull()
        ?: runCatching { obj["keys"]?.jsonArray }.getOrNull()
    val out = ArrayList<String>()
    if (arr != null) {
        arr.forEach { el ->
            val o = runCatching { el.jsonObject }.getOrNull()
            if (o == null) {
                out.add(el.toString())
            } else {
                val model = o.primInline("model") ?: o.primInline("protocol") ?: o.primInline("base") ?: "-"
                val ok = o.primInline("ok") == "true"
                val bits = ArrayList<String>()
                o.primInline("protocol")?.let { bits.add(it) }
                o.primInline("status")?.let { if (it != "0") bits.add("HTTP $it") }
                o.primInline("ms")?.let { if (it != "0") bits.add("${it}ms") }
                o.primInline("base")?.let { bits.add(it) }
                val tail = buildString {
                    if (bits.isNotEmpty()) append(" · ").append(bits.joinToString(" "))
                    o.primInline("queued")?.let { append(" · ").append(AppStrings.g(R.string.panel_provider_queued, it)) }
                    if (!ok) o.primInline("error")?.let { append(" · ").append(it) }
                }
                out.add((if (ok) "✓ " else "✗ ") + model + tail)
            }
        }
    }
    if (out.isEmpty()) out.add(obj.toString())
    return out
}

private fun JsonObject.primInline(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()

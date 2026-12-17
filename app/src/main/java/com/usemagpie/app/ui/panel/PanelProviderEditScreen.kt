package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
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
 * 供应商管理（A2）——单个供应商的原生操作台。
 *
 * 只做安全、语义明确的写操作：启用/停用、删除、连通性测试。
 * 刻意不在这里做「新增供应商 / 改名称·Key·URL」：那需要完整 provider 表单
 * （几百个字段 + 预设合并语义，见上游 providers.go 的 save 分支），猜错会破坏
 * 用户现有供应商。这几项在「完整面板」里做，页面底部有说明。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelProviderEditScreen(nav: NavController, providerId: String?) {
    var provider by remember { mutableStateOf<ProviderApi.P?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<List<String>?>(null) }
    var testErr by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    suspend fun load() {
        loading = true
        error = null
        if (providerId.isNullOrBlank()) {
            error = AppStrings.g(R.string.panel_provider_err_no_id)
            loading = false
            return
        }
        ProviderApi.fetch(nav.context)
            .onSuccess { r -> provider = r.providers.firstOrNull { it.id == providerId } }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
        if (provider == null && error == null) error = AppStrings.g(R.string.panel_provider_err_not_found)
        loading = false
    }

    LaunchedEffect(providerId) { load() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        provider?.title ?: stringResource(R.string.panel_providers_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.panel_cd_back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            when {
                loading -> {
                    Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
                provider == null -> Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(error ?: stringResource(R.string.panel_read_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text(stringResource(R.string.panel_retry)) }
                }
                else -> {
                    val p = provider!!
                    MagpieCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(p.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                StatusBadge(if (p.off) stringResource(R.string.panel_status_disabled) else if (p.ready) stringResource(R.string.panel_status_ready) else stringResource(R.string.panel_status_not_ready), p.off, p.ready)
                            }
                            Spacer(Modifier.height(6.dp))
                            InfoLine("ID", p.id)
                            val hostText = if (p.host.isBlank()) stringResource(R.string.panel_no_host) else p.host
                            InfoLine(stringResource(R.string.panel_addr_label), hostText)
                            if (p.preset.isNotBlank()) InfoLine(stringResource(R.string.panel_preset_label), p.preset)
                            p.billingKind?.takeIf { it.isNotBlank() }?.let { InfoLine(stringResource(R.string.panel_billing_label), it) }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            val target = !p.off
                            busy = true
                            scope.launch {
                                ProviderApi.setOn(nav.context, p.id, !target)
                                    .onSuccess { snackbar.showSnackbar(if (target) AppStrings.g(R.string.panel_status_disabled) else AppStrings.g(R.string.panel_provider_toast_enabled)); load() }
                                    .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.panel_provider_toast_action_failed, it.message ?: "")) }
                                busy = false
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text(if (p.off) stringResource(R.string.panel_provider_enable) else stringResource(R.string.panel_provider_disable)) }

                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            busy = true
                            testErr = null
                            testResult = null
                            scope.launch {
                                ProviderApi.test(nav.context, p.id)
                                    .onSuccess { testResult = flattenTest(it) }
                                    .onFailure { testErr = it.message ?: it.javaClass.simpleName }
                                busy = false
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text(if (busy) stringResource(R.string.panel_provider_testing) else stringResource(R.string.panel_provider_test)) }

                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text(stringResource(R.string.panel_provider_delete)) }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.panel_provider_edit_footer),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (confirmDelete && provider != null) {
        val p = provider!!
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.panel_provider_delete_title)) },
            text = { Text(stringResource(R.string.panel_provider_delete_msg, p.title)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    busy = true
                    scope.launch {
                        ProviderApi.delete(nav.context, p.id)
                            .onSuccess { snackbar.showSnackbar(AppStrings.g(R.string.panel_provider_toast_deleted)); nav.popBackStack() }
                            .onFailure { snackbar.showSnackbar(AppStrings.g(R.string.panel_provider_toast_delete_failed, it.message ?: "")) }
                        busy = false
                    }
                }) { Text(stringResource(R.string.panel_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.panel_cancel)) } },
        )
    }

    if (testResult != null || testErr != null) {
        AlertDialog(
            onDismissRequest = { testResult = null; testErr = null },
            title = { Text(stringResource(R.string.panel_provider_test)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (testErr != null) {
                        Text(testErr!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } else {
                        val rows = testResult.orEmpty()
                        if (rows.isEmpty()) Text(stringResource(R.string.panel_provider_no_result), style = MaterialTheme.typography.bodySmall)
                        rows.forEach { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 2.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { testResult = null; testErr = null }) { Text(stringResource(R.string.panel_ok)) } },
        )
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
        Text(value, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun StatusBadge(text: String, off: Boolean, ready: Boolean) {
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
private fun flattenTest(obj: JsonObject): List<String> {
    val arr = runCatching { obj["results"]?.jsonArray }.getOrNull()
        ?: runCatching { obj["keys"]?.jsonArray }.getOrNull()
    val out = ArrayList<String>()
    if (arr != null) {
        arr.forEach { el ->
            val o = runCatching { el.jsonObject }.getOrNull()
            if (o == null) {
                out.add(el.toString())
            } else {
                val model = o.prim("model") ?: o.prim("protocol") ?: o.prim("base") ?: "-"
                val ok = o.prim("ok") == "true"
                val bits = ArrayList<String>()
                o.prim("protocol")?.let { bits.add(it) }
                o.prim("status")?.let { if (it != "0") bits.add("HTTP $it") }
                o.prim("ms")?.let { if (it != "0") bits.add("${it}ms") }
                o.prim("base")?.let { bits.add(it) }
                val tail = buildString {
                    if (bits.isNotEmpty()) append(" · ").append(bits.joinToString(" "))
                    o.prim("queued")?.let { append(" · ").append(AppStrings.g(R.string.panel_provider_queued, it)) }
                    if (!ok) o.prim("error")?.let { append(" · ").append(it) }
                }
                out.add((if (ok) "✓ " else "✗ ") + model + tail)
            }
        }
    }
    if (out.isEmpty()) out.add(obj.toString())
    return out
}

private fun JsonObject.prim(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()

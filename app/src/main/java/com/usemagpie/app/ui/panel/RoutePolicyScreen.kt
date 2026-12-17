package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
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

/**
 * 路由策略（A4）：上游顺序 = 请求尝试优先级。
 *
 * 上游源码（internal/gui/providers.go / #499）明确写：Providers 页列出的顺序，
 * 就是「它们被尝试的顺序」。所以这里做的是「把供应商排个先后的优先级」，
 * 保存走 POST /api/providers/arrange {order:[id,...]}——与完整面板拖拽是同一份数据。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutePolicyScreen(nav: NavController) {
    var list by remember { mutableStateOf<List<ProviderApi.P>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    suspend fun load() {
        loading = true
        error = null
        ProviderApi.fetch(nav.context)
            .onSuccess { list = it.providers }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    // 上移 / 下移：先本地换位，再落库；失败回读还原
    fun move(from: Int, to: Int) {
        if (to !in list.indices || from !in list.indices || saving) return
        val changed = list.toMutableList().apply { add(to, removeAt(from)) }
        list = changed
        saving = true
        scope.launch {
            ProviderApi.arrange(nav.context, changed.map { it.id })
                .onSuccess { list = it.providers }
                .onFailure {
                    snackbar.showSnackbar(AppStrings.g(R.string.panel_route_toast_save_failed, it.message ?: AppStrings.g(R.string.panel_unknown_error)))
                    load()
                }
            saving = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.panel_route_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            stringResource(R.string.panel_route_sub),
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
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { scope.launch { load() } }, enabled = !loading) {
                            Icon(Icons.Default.Refresh, stringResource(R.string.panel_cd_refresh))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when {
                loading && list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.panel_route_loading), style = MaterialTheme.typography.bodySmall)
                    }
                }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.panel_read_failed), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(error ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text(stringResource(R.string.panel_retry)) }
                }
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "hint") {
                        MagpieCard(Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.panel_route_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                    itemsIndexed(list, key = { _, p -> p.id }) { idx, p ->
                        MagpieCard(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${idx + 1}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.width(28.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            p.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (p.off) {
                                            Spacer(Modifier.width(6.dp))
                                            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.errorContainer) {
                                                Text(
                                                    stringResource(R.string.panel_badge_off),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    val hostText = if (p.host.isBlank()) stringResource(R.string.panel_no_host) else p.host
                                    Text(
                                        hostText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { move(idx, idx - 1) },
                                    enabled = idx > 0 && !saving,
                                    modifier = Modifier.size(36.dp),
                                ) { Icon(Icons.Default.ArrowUpward, stringResource(R.string.panel_cd_up), modifier = Modifier.size(18.dp)) }
                                IconButton(
                                    onClick = { move(idx, idx + 1) },
                                    enabled = idx < list.size - 1 && !saving,
                                    modifier = Modifier.size(36.dp),
                                ) { Icon(Icons.Default.ArrowDownward, stringResource(R.string.panel_cd_down), modifier = Modifier.size(18.dp)) }
                            }
                        }
                    }
                    item(key = "footer") { Spacer(Modifier.height(8.dp)) }
                }
            }
        }
    }
}

package com.usemagpie.app.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import com.usemagpie.app.core.ProviderApi
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.launch

/**
 * 供应商原生页 —— 列表 + 单条管理。
 *
 * 响应式布局（list-detail）：
 *  - 窄屏（width < 600.dp）：保持原行为，点一行进 [PanelProviderEditScreen]。
 *  - 宽屏 / 平板 / 折叠屏（width >= 600.dp）：左列表 + 右详情双栏，默认选中第一个，
 *    点左侧行切换右侧 [ProviderInlineDetail]（不跳页）。右侧无选中项时显示占位。
 *
 * 阈值用 [BoxWithConstraints] 的 maxWidth 判断，不引入 material3-window-size-class 依赖。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelProvidersScreen(nav: NavController) {
    var resp by remember { mutableStateOf<ProviderApi.Resp?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    // 宽屏下当前选中的供应商 id（null 表示尚未手选，回落第一个）。
    var selectedId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        loading = true
        error = null
        ProviderApi.fetch(nav.context)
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
                        Text(stringResource(R.string.panel_providers_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            stringResource(R.string.panel_providers_sub, resp?.providers?.size ?: 0),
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
                    IconButton(onClick = { scope.launch { load() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.panel_cd_refresh))
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                loading && resp == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.panel_providers_loading), style = MaterialTheme.typography.bodySmall)
                    }
                }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.panel_providers_failed), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(error ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text(stringResource(R.string.panel_retry)) }
                }
                else -> {
                    val list = resp?.providers.orEmpty()
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val wide = maxWidth >= 600.dp
                        if (wide) {
                            // 默认选中第一个；手选失效（被删/换列表）时回落第一个。
                            val selected = list.firstOrNull { it.id == selectedId } ?: list.firstOrNull()
                            Row(Modifier.fillMaxSize()) {
                                ProviderListPane(
                                    modifier = Modifier.weight(0.42f).fillMaxHeight(),
                                    list = list,
                                    selectedId = selected?.id,
                                    onSelect = { p -> selectedId = p.id },
                                )
                                // 1dp 竖向分隔线（不依赖 Material3 的 VerticalDivider 版本）。
                                Box(
                                    Modifier
                                        .fillMaxHeight()
                                        .width(1.dp)
                                        .background(MaterialTheme.colorScheme.outlineVariant),
                                )
                                Box(Modifier.weight(0.58f).fillMaxHeight()) {
                                    if (selected == null) {
                                        ProviderDetailPlaceholder(Modifier.fillMaxSize())
                                    } else {
                                        ProviderInlineDetail(
                                            provider = selected,
                                            onChanged = { scope.launch { load() } },
                                        )
                                    }
                                }
                            }
                        } else {
                            // 窄屏：保持原导航行为。
                            ProviderListPane(
                                modifier = Modifier.fillMaxSize(),
                                list = list,
                                selectedId = null,
                                onSelect = { p -> nav.navigate("providerEdit?providerId=${p.id}") },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 左侧供应商列表（宽窄屏共用）。宽屏 selectedId 高亮当前行；窄屏传 null 不高亮。 */
@Composable
private fun ProviderListPane(
    modifier: Modifier,
    list: List<ProviderApi.P>,
    selectedId: String?,
    onSelect: (ProviderApi.P) -> Unit,
) {
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(list, key = { it.id }) { p ->
            ProviderRowCard(
                p = p,
                selected = p.id == selectedId,
                onClick = { onSelect(p) },
            )
        }
        item(key = "hint") {
            Text(
                stringResource(R.string.panel_providers_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "footer") { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun ProviderRowCard(p: ProviderApi.P, selected: Boolean, onClick: () -> Unit) {
    MagpieCard(
        Modifier.fillMaxWidth(),
        container = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        p.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (p.preset.isNotBlank() && p.preset != "custom") {
                        Spacer(Modifier.width(6.dp))
                        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(
                                stringResource(R.string.panel_preset_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (p.off) {
                        Spacer(Modifier.width(6.dp))
                        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.errorContainer) {
                            Text(
                                stringResource(R.string.panel_badge_off),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                val hostText = if (p.host.isBlank()) stringResource(R.string.panel_no_host) else p.host
                val billingText = p.billingKind?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.panel_billing_suffix, it) }
                val directText = if (p.unredacted) stringResource(R.string.panel_direct_suffix) else null
                Text(
                    listOfNotNull(hostText, billingText, directText).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 宽屏右侧无选中项时的占位。 */
@Composable
private fun ProviderDetailPlaceholder(modifier: Modifier) {
    Column(
        modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.panel_providers_placeholder_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.panel_providers_placeholder_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

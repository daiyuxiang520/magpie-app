package com.usemagpie.app.ui.log

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import kotlinx.coroutines.launch

// 终端底色与文字色固定（不随明暗主题变），保证日志块在两种主题下都是同一套对比度。
private val TermBg = Color(0xFF0D0F13)
private val TermFg = Color(0xFFC9D1D9)
private val TermDim = Color(0xFF7C8798)
private val TermApp = Color(0xFF9ECBFF)
private val TermErr = Color(0xFFFF8A80)
private val TermWarn = Color(0xFFFFCC80)

private val AnsiEscape = Regex("\u001B\\[[0-9;]*[A-Za-z]")
private val TimeLead = Regex(
    "^\\[?(\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\.\\d{1,6})?" +
        "|\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,6})?Z?" +
        "|\\d{4}/\\d{2}/\\d{2} \\d{2}:\\d{2}:\\d{2})\\]?\\s*"
)

private enum class Level { APP, ERROR, WARN, BODY }

private class Parsed(val time: String, val body: String, val level: Level)

/** 只做一次轻量切分，结果在 item 内按行内容缓存（remember(line)），不会每帧重算。 */
private fun parse(raw: String): Parsed {
    val line = AnsiEscape.replace(raw, "")
    val m = TimeLead.find(line)
    val time: String
    val body: String
    if (m != null) {
        val t = m.groupValues[1]
        time = when {
            t.contains('T') -> t.substringAfter('T').take(8)
            t.contains(' ') -> t.substringAfter(' ').take(8)
            else -> t.take(8)
        }
        body = line.substring(m.range.last + 1)
    } else {
        time = ""
        body = line
    }
    val low = body.lowercase()
    val level = when {
        line.contains("[app]") -> Level.APP
        low.contains("error") || low.contains("fail") || low.contains("panic") || low.contains("fatal") -> Level.ERROR
        low.contains("warn") || low.contains("timeout") || low.contains("retry") -> Level.WARN
        else -> Level.BODY
    }
    return Parsed(time, body, level)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(nav: NavController, vm: LogViewModel = viewModel()) {
    val lines by vm.lines.collectAsStateWithLifecycle()
    var paused by remember { mutableStateOf(false) }
    var pausedAt by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var levelFilter by remember { mutableStateOf<Level?>(null) }
    val listState = rememberLazyListState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // 搜索/级别过滤。没开过滤时直接返回 lines，零额外解析开销（绝大多数时间走这条）。
    val shown by remember(lines, query, levelFilter) {
        derivedStateOf {
            if (query.isBlank() && levelFilter == null) {
                lines
            } else {
                lines.filter { line ->
                    val levelOk = levelFilter == null || parse(line).level == levelFilter
                    val textOk = query.isBlank() || line.contains(query, ignoreCase = true)
                    levelOk && textOk
                }
            }
        }
    }
    val filtering = query.isNotBlank() || levelFilter != null

    // SAF 导出：用户选好位置后，把「点确定那一刻屏幕上显示的内容」写成 .log。
    // 日志还在滚动，所以先把 shown 快照下来再进协程，避免导出期间又追加了新行、
    // 文件和用户看到的对不上。拼字符串和写盘都在 VM 的 IO 线程里做。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val snapshot = shown
        val wasFiltered = filtering
        scope.launch {
            val n = vm.exportTo(uri, snapshot)
            val msg = when {
                n < 0 -> AppStrings.g(R.string.usage_export_failed)
                n == 0 -> AppStrings.g(R.string.usage_log_export_empty)
                wasFiltered -> AppStrings.g(R.string.usage_log_export_done_filtered, n)
                else -> AppStrings.g(R.string.usage_log_export_done, n)
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    // 只在「用户本来就在底部」时才跟着滚。原来无条件 scrollToItem：
    // 用户往上翻想看旧日志，每来一行就被拽回底部，根本读不了。
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last == null || last.index >= info.totalItemsCount - 1
        }
    }

    LaunchedEffect(shown.size, paused, atBottom, filtering) {
        if (!paused && atBottom && shown.isNotEmpty()) listState.scrollToItem(shown.size - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.usage_log_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.usage_common_back))
                    }
                },
                actions = {
                    // 导出放在顶栏：下面状态条已经挤了「复制」「暂停」，不再往里塞。
                    // 导出的是当前显示的内容（有过滤就是过滤后的），空列表时禁用。
                    IconButton(
                        onClick = { exportLauncher.launch(vm.logFileName()) },
                        enabled = shown.isNotEmpty(),
                    ) {
                        Icon(Icons.Default.FileDownload, stringResource(if (filtering) R.string.usage_log_export_filtered else R.string.usage_log_export))
                    }
                    IconButton(onClick = { vm.clear() }) { Icon(Icons.Default.Delete, stringResource(R.string.usage_log_clear)) }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().background(TermBg)) {
            // 搜索 + 级别过滤：只在需要时展开，平时不占高度
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                placeholder = { Text(stringResource(R.string.usage_log_search_placeholder), style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotBlank()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.usage_log_clear_search), Modifier.size(16.dp)) }
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TermFg, unfocusedTextColor = TermFg,
                    cursorColor = TermApp, focusedBorderColor = TermApp,
                    unfocusedBorderColor = TermDim, focusedPlaceholderColor = TermDim,
                    unfocusedPlaceholderColor = TermDim, focusedLeadingIconColor = TermDim,
                    unfocusedLeadingIconColor = TermDim,
                ),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val filters = listOf(null to stringResource(R.string.usage_log_filter_all), Level.ERROR to stringResource(R.string.usage_log_filter_error), Level.WARN to stringResource(R.string.usage_log_filter_warn), Level.APP to "App")
                filters.forEach { (lv, label) ->
                    FilterChip(
                        selected = levelFilter == lv,
                        onClick = { levelFilter = lv },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color(0xFF151A22),
                            selectedContainerColor = Color(0xFF2A3340),
                            labelColor = TermDim,
                            selectedLabelColor = TermFg,
                        ),
                    )
                }
                if (filtering) {
                    Spacer(Modifier.weight(1f))
                    Text(stringResource(R.string.usage_log_line_count, shown.size), style = MaterialTheme.typography.labelSmall, color = TermDim)
                }
            }
            // 跟随状态条：暂停时明确变琥珀色并给出「继续」，不再靠一个图标猜状态。
            Row(
                Modifier.fillMaxWidth()
                    .background(if (paused) Color(0xFF35260F) else Color(0xFF151A22))
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(7.dp).clip(CircleShape)
                        .background(if (paused) Color(0xFFFFB74D) else Color(0xFF6BD68B)),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = if (paused) {
                        val pending = (lines.size - pausedAt).coerceAtLeast(0)
                        stringResource(R.string.usage_log_paused, pending)
                    } else {
                        stringResource(R.string.usage_log_following, lines.size)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (paused) Color(0xFFFFDFAC) else TermDim,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { copyAll(ctx, shown.joinToString("\n"), shown.size) }) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(15.dp), tint = TermFg)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.usage_common_copy), style = MaterialTheme.typography.labelMedium, color = TermFg)
                }
                TextButton(onClick = {
                    if (!paused) pausedAt = lines.size
                    paused = !paused
                    vm.setPaused(paused)
                }) {
                    Icon(
                        if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        null,
                        Modifier.size(16.dp),
                        tint = if (paused) Color(0xFFFFDFAC) else TermFg,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(if (paused) R.string.usage_log_resume else R.string.usage_log_pause),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (paused) Color(0xFFFFDFAC) else TermFg,
                    )
                }
            }

            Box(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            if (filtering) Icons.Default.Search else Icons.Default.Terminal,
                            null, tint = TermDim, modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(if (filtering) R.string.usage_log_empty_filtered else R.string.usage_log_empty),
                            color = TermFg, style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(if (filtering) R.string.usage_log_empty_filtered_hint else R.string.usage_log_empty_hint),
                            color = TermDim, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        itemsIndexed(shown, key = { i, _ -> i }) { _, line ->
                            val p = remember(line) { parse(line) }
                            LogRow(p)
                        }
                    }
                }

                // 翻上去看历史时给一个明确的回底入口（过滤时隐藏，避免索引对不上）
                if (!filtering && lines.isNotEmpty() && !atBottom) {
                    FilledTonalButton(
                        onClick = { scope.launch { listState.animateScrollToItem(lines.size - 1) } },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.ArrowDownward, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.usage_log_back_to_bottom), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogRow(p: Parsed) {
    val bodyColor = when (p.level) {
        Level.APP -> TermApp
        Level.ERROR -> TermErr
        Level.WARN -> TermWarn
        Level.BODY -> TermFg
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.Top) {
        if (p.time.isNotEmpty()) {
            Text(
                p.time,
                color = TermDim,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                modifier = Modifier.width(52.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            p.body,
            color = bodyColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun copyAll(ctx: Context, text: String, count: Int) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("magpie log ($count lines)", text))
}

package com.usemagpie.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.CrashCatcher
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃诊断页：只读展示 [CrashCatcher] 落在 filesDir/crash 里的崩溃现场。
 *
 * 数据来源是 App 私有目录，不联网、不外发；这里做的只有「看 / 复制 / 分享 / 导出 / 清空」。
 * 列表只读文件头，点开某一项才读全文。
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(nav: NavController) {
    val ctx = nav.context
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    var reports by remember { mutableStateOf<List<CrashCatcher.Report>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var detail by remember { mutableStateOf<CrashCatcher.Report?>(null) }
    var detailText by remember { mutableStateOf<String?>(null) }
    var confirmingClear by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }

    suspend fun reload() {
        loading = true
        reports = withContext(Dispatchers.IO) { CrashCatcher.listReports(ctx) }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    fun openReport(r: CrashCatcher.Report) {
        detail = r
        detailText = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { CrashCatcher.readReport(ctx, r.name) }
            // 快速切换记录时，先前那次读取可能后返回；名字不匹配就丢弃，避免串台显示旧记录。
            if (detail?.name == r.name) {
                detailText = result ?: AppStrings.g(R.string.usage_diag_read_failed)
            }
        }
    }

    fun closeDetail() {
        detail = null
        detailText = null
    }

    // SAF 导出：选好位置后把「点确定那一刻」的列表快照拼成一份 txt 写出去。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val snap = reports
        if (uri != null) {
            if (snap.isEmpty()) {
                scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.usage_diag_export_empty)) }
            } else {
                scope.launch {
                    val msg = withContext(Dispatchers.IO) { exportAll(ctx, uri, snap) }
                    snackbar.showSnackbar(msg)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            stringResource(R.string.usage_diag_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            stringResource(R.string.usage_diag_subtitle, reports.size),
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
                    IconButton(onClick = { scope.launch { reload() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.usage_common_refresh))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    loading && reports.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.height(10.dp))
                            Text(stringResource(R.string.usage_diag_loading), style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    reports.isEmpty() -> EmptyState()

                    else -> LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(reports, key = { it.name }) { r ->
                            ReportCard(r) { openReport(r) }
                        }
                    }
                }
            }

            // 底部操作条：导出全部 / 清空记录
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { exportLauncher.launch("magpie-crash-${fileStamp()}.txt") },
                    enabled = reports.isNotEmpty() && !loading && !clearing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.usage_diag_export_all))
                }
                OutlinedButton(
                    onClick = { confirmingClear = true },
                    enabled = reports.isNotEmpty() && !loading && !clearing,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Default.DeleteOutline, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.usage_diag_clear))
                }
            }
        }
    }

    // 全文弹窗：等宽字体、可滚动选中、可复制 / 分享
    val shown = detail
    if (shown != null) {
        Dialog(
            onDismissRequest = { closeDetail() },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            // 每份记录各自一份滚动位置：换一条记录时从顶部开始，而不是停在上一份的滚动处。
            val scrollState = remember(shown.name) { ScrollState(0) }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                titleOf(shown),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildString {
                                    append(shown.name)
                                    append(" · ")
                                    append(formatSize(shown.size))
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { closeDetail() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Close, stringResource(R.string.usage_common_close), modifier = Modifier.size(18.dp))
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Box(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                        val text = detailText
                        if (text == null) {
                            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                        } else {
                            SelectionContainer {
                                Text(
                                    text,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.verticalScroll(scrollState),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            enabled = detailText != null,
                            onClick = {
                                detailText?.let { t ->
                                    clipboard.setText(AnnotatedString(t))
                                    Toast.makeText(ctx, AppStrings.g(R.string.usage_diag_copied), Toast.LENGTH_SHORT).show()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.usage_common_copy))
                        }
                        OutlinedButton(
                            enabled = detailText != null,
                            onClick = { detailText?.let { t -> shareText(ctx, AppStrings.g(R.string.usage_diag_share_subject, shown.name), t) } },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.usage_diag_share))
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { closeDetail() }) { Text(stringResource(R.string.usage_common_close)) }
                    }
                }
            }
        }
    }

    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text(stringResource(R.string.usage_diag_clear_title)) },
            text = {
                Text(stringResource(R.string.usage_diag_clear_msg, reports.size))
            },
            confirmButton = {
                TextButton(
                    enabled = !clearing,
                    onClick = {
                        confirmingClear = false
                        clearing = true
                        scope.launch {
                            try {
                                val n = withContext(Dispatchers.IO) { CrashCatcher.clearAll(ctx) }
                                reload()
                                snackbar.showSnackbar(if (n > 0) AppStrings.g(R.string.usage_diag_cleared, n) else AppStrings.g(R.string.usage_diag_clear_empty))
                            } finally {
                                // 任何一步失败都要复位，否则底部两个按钮永久禁用。
                                clearing = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.usage_diag_clear_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = false }) { Text(stringResource(R.string.usage_common_cancel)) }
            },
        )
    }
}

@Composable
private fun EmptyState() {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.BugReport,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.usage_diag_empty_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.usage_diag_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ReportCard(r: CrashCatcher.Report, onClick: () -> Unit) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Text(
                titleOf(r),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                buildString {
                    append(formatTime(r.time))
                    append(" · ")
                    append(formatSize(r.size))
                },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                if (r.summary.isNotBlank()) r.summary else r.name,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------- 辅助

/** 标题取异常类名；解析不出类名时退回文件名。 */
private fun titleOf(r: CrashCatcher.Report): String {
    val s = r.summary
    val i = s.indexOf(": ")
    return when {
        i > 0 -> s.substring(0, i)
        s.isNotBlank() -> s
        else -> r.name
    }
}

private fun formatTime(d: Date?): String =
    if (d == null) AppStrings.g(R.string.usage_diag_time_unknown) else SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(d)

private fun formatSize(n: Long): String =
    when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", n / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", n / 1024.0 / 1024.0)
    }

private fun fileStamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

/** 拼一份可读的 txt：每份记录前面加文件名分隔行。 */

/**
 * 导出前的凭据脱敏。
 *
 * 崩溃栈里经常带着真实凭据：面板 URL 的 `?k=`、`Authorization: Bearer ...`、
 * `sk-` 开头的 key、`token=xxx` 这类查询参数。以前只写了一行「可能含敏感信息」的提醒，
 * 等于把风险丢给用户；这里做实际替换。
 *
 * 原则：**保留键名、只抹值**，这样排查时还能看出「是哪一类凭据出问题」。
 */
private fun redact(raw: String): String {
    var t = raw
    // OpenAI 风格密钥：sk-xxxx / sk-proj-xxxx
    t = t.replace(Regex("""sk-[A-Za-z0-9_-]{8,}"""), "sk-***")
    // Bearer / Basic 认证头
    t = t.replace(Regex("""(?i)(bearer|basic)\s+[A-Za-z0-9._~+/=-]{8,}"""), "$1 ***")
    // key=value / key: value 形式的常见凭据（键名保留）
    t = t.replace(
        Regex("""(?i)(token|api[_-]?key|apikey|secret|password|passwd|authorization|cookie|magpie_web[_a-z]*|access[_-]?token|refresh[_-]?token)(\s*[=:]\s*|\s+)([^\s"'&,;]{6,})"""),
        "$1$2***"
    )
    // 面板地址里的 web key：?k=xxx / &k=xxx
    t = t.replace(Regex("""([?&]k=)[^&\s"']+"""), "$1***")
    // 邮箱（崩溃里常有账号标识）
    t = t.replace(Regex("""([A-Za-z0-9._%+-]{1,64})@([A-Za-z0-9.-]+\.[A-Za-z]{2,})""")) { m ->
        val name = m.groupValues[1]
        val masked = if (name.length <= 2) "*".repeat(name.length) else name.first() + "***" + name.last()
        "$masked@${m.groupValues[2]}"
    }
    return t
}

private fun exportAll(ctx: Context, uri: Uri, reports: List<CrashCatcher.Report>): String =
    try {
        val sb = StringBuilder()
        sb.append(AppStrings.g(R.string.usage_diag_export_header))
        sb.append(AppStrings.g(R.string.usage_diag_export_time_label)).append(formatTime(Date())).append('\n')
        sb.append(AppStrings.g(R.string.usage_diag_export_summary, reports.size))
        for (r in reports) {
            sb.append("===== ").append(r.name).append(" =====\n")
            sb.append(redact(CrashCatcher.readReport(ctx, r.name) ?: AppStrings.g(R.string.usage_diag_read_failed_paren)))
            sb.append("\n\n")
        }
        val out = ctx.contentResolver.openOutputStream(uri)
        if (out == null) {
            AppStrings.g(R.string.usage_diag_export_open_failed)
        } else {
            out.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
            AppStrings.g(R.string.usage_diag_export_done, reports.size)
        }
    } catch (e: Exception) {
        AppStrings.g(R.string.usage_diag_export_error, e.message ?: e.javaClass.simpleName)
    }

private fun shareText(ctx: Context, subject: String, text: String) {
    try {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, AppStrings.g(R.string.usage_diag_share_chooser))
        // 兼容非 Activity Context：不落在 NEW_TASK 上会在个别入口抛 AndroidRuntimeException。
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
    } catch (e: android.os.TransactionTooLargeException) {
        // EXTRA_TEXT 走 Binder，超大栈会超 1MB 事务上限；给可操作的提示，别误报「没有应用」。
        Toast.makeText(ctx, AppStrings.g(R.string.usage_diag_too_large), Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        Toast.makeText(ctx, AppStrings.g(R.string.usage_diag_no_share_app), Toast.LENGTH_SHORT).show()
    }
}
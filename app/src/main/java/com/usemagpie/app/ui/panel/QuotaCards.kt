package com.usemagpie.app.ui.panel

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.compose.ui.res.stringResource
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.QuotaApi
import com.usemagpie.app.core.QuotaHistory
import com.usemagpie.app.core.Settings
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun AccountCard(q: QuotaApi.Quota, now: Instant, alertPct: Int, trend: List<Pair<String, Double>> = emptyList()) {
    val isError = isRealError(q)
    val transient = q.error.isNotBlank() && isTransientError(q.error)
    val signal = accountSignal(q, alertPct)
    var expanded by remember { mutableStateOf(false) }
    MagpieCard(Modifier.fillMaxWidth()) {
        Column {
            if (isError) {
                // 真正读失败才画红顶条；插件加载中不标红
                Box(Modifier.fillMaxWidth().height(3.dp).background(MaterialTheme.colorScheme.error))
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // ── 头部：头像 + 名称 + 状态徽章 + plan/kind ──
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape)
                            .background(
                                when {
                                    isError -> MaterialTheme.colorScheme.error
                                    transient -> MaterialTheme.colorScheme.surfaceVariant
                                    else -> MaterialTheme.colorScheme.primaryContainer
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            (q.name.ifBlank { q.provider }).trim().take(1).uppercase().ifBlank { "?" },
                            color = if (isError) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            q.name.ifBlank { q.provider }.ifBlank { AppStrings.g(R.string.panel_quota_unknown_account) },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val account = q.alias.ifBlank { q.user }
                        if (account.isNotBlank()) {
                            Text(
                                maskAccount(account),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        StatusBadge(signal, isError, transient)
                        val right = listOf(q.plan.trim(), kindLabel(q.kind))
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (right.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                right,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (isError || transient) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                q.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                // 关键：错误文案默认最多 2 行，不再让长英文段落刷屏
                                maxLines = if (expanded) Int.MAX_VALUE else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // 文案较长时才给「展开/收起」
                            if (q.error.length > 90) {
                                TextButton(
                                    onClick = { expanded = !expanded },
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp),
                                ) {
                                    Text(
                                        if (expanded) stringResource(R.string.panel_recent_collapse) else stringResource(R.string.panel_quota_expand_all),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                    val readAt = QuotaApi.parseInstant(q.readAt) ?: QuotaApi.parseInstant(q.asOf)
                    if (readAt != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.panel_quota_last_read, absTime(readAt)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // ── 每个窗口一行 ──
                    q.windows.forEach { w -> WindowRow(w, now, alertPct) }
                    // ── 余额 ──
                    BalanceLines(q)
                    // ── 近 7 天剩余趋势（有历史才画）──
                    TrendLine(trend)
                }
            }
        }
    }
}

@Composable
internal fun WindowRow(w: QuotaApi.QuotaSpan, now: Instant, alertPct: Int) {
    Spacer(Modifier.height(8.dp))
    // 钱包余额 / 纯文本 / 未读：没有百分比可画
    val noShare = w.text || w.balance != null || w.notReadSince != null
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                w.name.ifBlank { w.lane.ifBlank { AppStrings.g(R.string.panel_quota_window) } },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 96.dp),
            )
            Spacer(Modifier.width(8.dp))
            when {
                w.unlimited -> Text(
                    stringResource(R.string.panel_quota_unlimited),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                noShare -> Text(
                    walletText(w),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                else -> {
                    ProgressBar(
                        fraction = (w.used / 100.0).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.panel_quota_used, pct(w.used)),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (w.remaining <= alertPct.toDouble()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        // 小字：绝对计数 + display + 重置时间
        val details = ArrayList<String>(3)
        if (!w.unlimited && !noShare) {
            if (w.limit > 0.0) {
                val unit = if (w.unit.isNotBlank()) " ${w.unit}" else ""
                details.add("${fmtNum(w.amount)}/${fmtNum(w.limit)}$unit")
            }
            if (w.display.isNotBlank()) details.add(w.display)
        }
        QuotaApi.parseInstant(w.resetsAt)?.let { details.add(resetText(it, now)) }
        if (details.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                details.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        QuotaApi.parseInstant(w.runsOutAt)?.let {
            Text(
                stringResource(R.string.panel_quota_runs_out, absTime(it)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 手画进度条（不用 LinearProgressIndicator，避免 M3 版本签名差异）。 */
@Composable
internal fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val f = fraction.coerceIn(0f, 1f)
    Box(
        modifier
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (f > 0f) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(f)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
internal fun StatusBadge(signal: Signal, isError: Boolean, transient: Boolean = false) {
    val text: String
    val container: androidx.compose.ui.graphics.Color
    val content: androidx.compose.ui.graphics.Color
    when {
        isError -> {
            text = stringResource(R.string.panel_read_failed)
            container = MaterialTheme.colorScheme.errorContainer
            content = MaterialTheme.colorScheme.onErrorContainer
        }
        transient -> {
            text = stringResource(R.string.panel_quota_loading)
            container = MaterialTheme.colorScheme.surfaceVariant
            content = MaterialTheme.colorScheme.onSurfaceVariant
        }
        signal == Signal.BAD -> {
            text = stringResource(R.string.panel_quota_used_up)
            container = MaterialTheme.colorScheme.errorContainer
            content = MaterialTheme.colorScheme.onErrorContainer
        }
        signal == Signal.WARN -> {
            text = stringResource(R.string.panel_filter_near_limit)
            container = MaterialTheme.colorScheme.tertiaryContainer
            content = MaterialTheme.colorScheme.onTertiaryContainer
        }
        else -> {
            text = stringResource(R.string.panel_quota_status_ok)
            container = MaterialTheme.colorScheme.secondaryContainer
            content = MaterialTheme.colorScheme.onSecondaryContainer
        }
    }
    Surface(shape = RoundedCornerShape(6.dp), color = container) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

// ───────── 纯函数工具 ─────────

/** 多条同文案读取失败聚合成一张卡：标题显示数量，文案折叠 2 行，点开列出账号。 */
@Composable
internal fun ErrorGroupCard(errorText: String, names: List<String>, label: String = AppStrings.g(R.string.panel_read_failed)) {
    var expanded by remember { mutableStateOf(false) }
    // 「无余额信息」是配置提示（key 不限量、中转站不返回余额），不是故障 → 用中性灰
    val neutral = label == AppStrings.g(R.string.panel_quota_no_balance_info)
    val accent = if (neutral) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
    val accentContainer = if (neutral) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer
    val accentOnContainer = if (neutral) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer
    MagpieCard(Modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth().height(3.dp).background(accentContainer))
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(accentContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = accentOnContainer, modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.panel_quota_group_title, names.size, label),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(shape = RoundedCornerShape(6.dp), color = accentContainer) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = accentOnContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = accent,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (names.isNotEmpty()) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp),
                    ) {
                        Text(if (expanded) stringResource(R.string.panel_quota_collapse_accounts) else stringResource(R.string.panel_quota_expand_accounts, names.size), style = MaterialTheme.typography.labelSmall)
                    }
                    if (expanded) {
                        names.forEach { n ->
                            Text(
                                "· $n",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 余额展示（含 sharedBalance 去重）。
 *
 * 上游 `/api/usage/quotas` 里，同一个账号下多个 key 会各自带一份 balance，并用
 * `sharedBalance` 标明「这份余额其实是账号的，已经记在另一个 key 上」。原来忽略它，
 * 4 个免费 key 就各画一次 $6.00，看起来像 4 个账号都有 6 美元 —— 金额是重的。
 */
@Composable
internal fun BalanceLines(q: QuotaApi.Quota, muted: Boolean = false) {
    if (q.balance.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        val shared = q.sharedBalance.isNotBlank()
        Text(
            if (shared) stringResource(R.string.panel_quota_balance_shared, q.balance) else stringResource(R.string.panel_quota_balance, q.balance),
            style = if (shared || muted) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
            color = if (shared || muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
    if (q.balanceSplit.isNotEmpty()) {
        q.balanceSplit.forEach { part ->
            val label = part.label.trim()
            val text = part.text.trim().ifBlank { part.percent?.let { pct(it) } ?: "" }
            val line = listOf(label, text).filter { it.isNotBlank() }.joinToString(" ")
            if (line.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 同一 provider 下多个 key 合并成的一张「账号卡」。
 *
 * 用户反馈：4 个「免费」原本 4 张卡、每张都写「余额 $6.00」，既重复也让人误以为有 4 份钱。
 * 现在一张卡：头部写 provider + 「N 个 key」，余额**相同只写一次**（标账号共用），
 * 不同才逐个 key 单独写（例如两个「我爱破解」$80 / $75）。
 */
@Composable
internal fun ProviderCard(
    keys: List<QuotaApi.Quota>,
    now: Instant,
    alertPct: Int,
    trends: Map<String, List<Pair<String, Double>>>,
) {
    val worst = when {
        keys.any { accountSignal(it, alertPct) == Signal.BAD } -> Signal.BAD
        keys.any { accountSignal(it, alertPct) == Signal.WARN } -> Signal.WARN
        else -> Signal.OK
    }
    val provider = keys.first().provider.ifBlank { keys.first().name }
    // 只有「每个 key 都报出了余额，且完全相同」才认为它们是同一个账号的钱；
    // 若部分 key 没有余额，不能把缺的也算进同一个数里。
    val balances = keys.map { it.balance }
    val sameBalance = balances.all { it.isNotBlank() } && balances.distinct().size == 1
    // 余额相同 → 是同一账号的钱，只在头部写一次；不同 → 每个 key 各写各的
    val accountBalance = if (sameBalance) balances.first() else ""

    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        provider.trim().take(1).uppercase().ifBlank { "?" },
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        provider.ifBlank { AppStrings.g(R.string.panel_quota_unknown_account) },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (accountBalance.isNotBlank()) stringResource(R.string.panel_quota_keys_with_balance, keys.size, accountBalance)
                        else stringResource(R.string.panel_quota_keys, keys.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 全是「加载中」的 provider（如 3 个 WorkBuddy）要显示加载中，
                // 不能因为无窗口数据就显示「正常」——与单卡 AccountCard 口径一致
                val allTransient = keys.isNotEmpty() && keys.all { it.error.isNotBlank() && isTransientError(it.error) }
                StatusBadge(worst, isError = false, transient = allTransient)
            }

            keys.forEachIndexed { i, q ->
                if (i > 0) {
                    HorizontalDivider(
                        Modifier.padding(top = 8.dp, bottom = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                val who = q.alias.ifBlank { q.user }
                if (who.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        maskAccount(who),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (q.error.isNotBlank()) {
                    // 同一 provider 下混着「加载中」的 key（如 WorkBuddy 的 bun 未就绪）：
                    // 中性灰一行说明，不标红、不丢信息
                    Spacer(Modifier.height(6.dp))
                    Text(
                        q.error.trim(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    q.windows.forEach { w -> WindowRow(w, now, alertPct) }
                    // 余额相同已在头部统一写过，这里不再重复
                    if (!sameBalance) BalanceLines(q)
                    TrendLine(trends[trendKey(q)].orEmpty())
                }
            }
        }
    }
}

/**
 * 近 7 天「最紧张窗口剩余」迷你趋势：一条 40dp 高的折线 + 首尾日期。
 * 纯 Canvas 手画，不引图表库；不足 2 天数据时不画（与 QuotaHistory.series 同口径）。
 */
@Composable
internal fun TrendLine(points: List<Pair<String, Double>>) {
    if (points.size < 2) return
    val cs = MaterialTheme.colorScheme
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.panel_quota_trend_days, points.size),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        Spacer(Modifier.width(6.dp))
        androidx.compose.foundation.Canvas(
            Modifier.weight(1f).height(34.dp),
        ) {
            val n = points.size
            val dx = if (n > 1) size.width / (n - 1) else size.width
            // y：0% 在底，100% 在顶
            fun yOf(r: Double): Float {
                val t = (r / 100.0).coerceIn(0.0, 1.0).toFloat()
                return size.height - t * size.height
            }
            val path = androidx.compose.ui.graphics.Path()
            points.forEachIndexed { i, (_, r) ->
                val x = dx * i
                val y = yOf(r)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path,
                color = cs.primary,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f),
            )
            // 末点画一个圆，强调「现在」
            val last = points.last().second
            drawCircle(
                color = cs.primary,
                radius = 3.5f,
                center = androidx.compose.ui.geometry.Offset(dx * (n - 1), yOf(last)),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            points.first().first.let { if (it.length >= 10) it.substring(5) else it } + " " + stringResource(R.string.panel_quota_trend_to_now) +
                " · 最新 " + pct(points.last().second),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 轻量包提示：装了不含 libmagpiebun.so 的包时，插件类供应商的额度读不出来，得说清楚。 */
@Composable
internal fun LightPackageHint(ctx: android.content.Context, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.panel_quota_light_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                Text(stringResource(R.string.panel_quota_got_it), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

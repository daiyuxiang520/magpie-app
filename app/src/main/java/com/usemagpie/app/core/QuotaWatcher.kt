package com.usemagpie.app.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.usemagpie.app.MainActivity
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * 账号额度预警 —— 「P2 额度预警」。
 *
 * 由 GatewayService 的看门狗每轮在 IO 线程调用 [check]：
 *  - 内部节流：距上次检查 < [THROTTLE_MS]（10 分钟）直接 return，时间戳存 SharedPreferences；
 *  - 只读缓存：QuotaApi.fetch(ctx, asked = false)，**绝不** asked=true 触发厂商重读；
 *  - 命中条件（任一账号的任一窗口）：
 *      · remaining <= 10 且 !unlimited && !text && balance == null && !aside && !credits；
 *      · 或该账号 quota.error 命中 429 / 限流 / rate limit；
 *  - 去重：key = 「天|provider|user|窗口名|10」写进 SharedPreferences，同日同档只提醒一次；
 *    账号恢复正常后**不**清 key（简单可靠优先，避免反复弹）。
 *  - 通知：独立 channel "magpie_quota"（名「magpie 额度提醒」，IMPORTANCE_DEFAULT），
 *    独立 notif id [NOTIF_ID]（1001/1002/1003 已被网关常驻/旧日志/限额占用，这里用 1004）。
 *  - 全部 try/catch，绝不抛；读额度失败静默 return（不刷日志噪音）。
 *
 * 注意：判定口径与 ui/panel/PanelAccountsScreen 的「快用完」保持同一容忍度（remaining<=10 才是告警档）。
 */
class QuotaWatcher(private val ctx: Context) {

    /** 供 GatewayService 在 ioScope 里调用；自身完成节流、读缓存、判定、通知。 */
    suspend fun check() {
        try {
            // 阈值 / 开关读设置。注意：告警可以关，但「额度历史」要一直记（额度页的趋势要用），
            // 所以这里不提前 return，改成算出 alertOn 之后只在发通知那一步判断。
            val s = Settings.get(ctx).state.value
            val pct = s.quotaAlertPct
            val alertOn = s.quotaAlertOn && pct > 0
            val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val nowMs = System.currentTimeMillis()
            val last = sp.getLong(KEY_LAST_CHECK, 0L)
            if (last > 0L && nowMs - last < THROTTLE_MS) return
            // 先落时间戳：无论后面失败与否，10 分钟内不再重复读，避免失败时反复打面板
            sp.edit().putLong(KEY_LAST_CHECK, nowMs).apply()

            // 只读缓存，禁止触发厂商重读
            val quotas = QuotaApi.fetch(ctx, asked = false).getOrNull() ?: return

            // 额度历史：与告警开关无关，每轮读到的读数顺手落盘（额度页画趋势用）
            runCatching { QuotaHistory.record(ctx, quotas) }
            if (!alertOn) return

            val day = LocalDate.now().toString()
            val hits = ArrayList<String>(3)
            val keys = ArrayList<String>(4)

            for (q in quotas) {
                // 1) 读失败且命中限流关键字（如 429）
                if (q.error.isNotBlank() && isRateLimited(q.error)) {
                    val key = "$day|${q.provider}|${q.user}|!rate|0"
                    if (!sp.getBoolean(key, false)) {
                        keys.add(key)
                        hits.add("${shownName(q)} · 读取被限流")
                    }
                    continue
                }
                // 2) 任一窗口快用完
                for (w in q.windows) {
                    if (!isLow(w, pct)) continue
                    val key = "$day|${q.provider}|${q.user}|${winName(w)}|$pct"
                    if (sp.getBoolean(key, false)) continue
                    keys.add(key)
                    val remPct = Math.round(w.remaining).toInt()
                    hits.add("${shownName(q)} · ${winName(w)} 只剩 ${remPct}%${resetSuffix(w.resetsAt)}")
                }
            }
            if (hits.isEmpty()) return

            // 先真正发出，成功后再写去重：通知权限关闭/发送失败时不标记，下次还能再试
            val sent = notify("magpie 账号额度告急", hits.take(3).joinToString("；"))
            if (sent) {
                val ed = sp.edit()
                for (k in keys) ed.putBoolean(k, true)
                ed.apply()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 绝不抛：看门狗不能因额度检查中断（CancellationException 除外，需向上传播）
        }
    }

    private fun isRateLimited(err: String): Boolean {
        val e = err.lowercase()
        return CODE_429.containsMatchIn(e) ||
            e.contains("限流") ||
            e.contains("rate limit") ||
            e.contains("rate-limit") ||
            e.contains("too many requests")
    }

    /** 窗口是否「快用完」：排除不限量 / 纯文本 / 钱包余额 / aside / credits。 */
    private fun isLow(w: QuotaApi.QuotaSpan, pct: Int): Boolean {
        if (w.unlimited || w.text) return false
        if (w.balance != null) return false
        if (w.aside || w.credits) return false
        return w.remaining <= pct.toDouble()
    }

    /** 账号展示名：「name/provider + 打码后的 user/alias」。 */
    private fun shownName(q: QuotaApi.Quota): String {
        val base = q.name.ifBlank { q.provider }.ifBlank { "账号" }
        val who = q.alias.ifBlank { q.user }
        return if (who.isBlank()) base else "$base ${maskAccount(who)}"
    }

    private fun winName(w: QuotaApi.QuotaSpan): String =
        w.name.ifBlank { w.lane.ifBlank { "额度" } }

    /** 「，X 小时后重置 / ，X 天后重置」，解析失败返回空串。 */
    private fun resetSuffix(resetsAt: String?): String {
        val i = QuotaApi.parseInstant(resetsAt) ?: return ""
        val dur = Duration.between(Instant.now(), i)
        return when {
            dur.isNegative || dur.isZero -> "，即将重置"
            dur.toHours() < 24L -> "，${dur.toHours()} 小时后重置"
            else -> "，${dur.toDays()} 天后重置"
        }
    }

    /** 邮箱 / 账号名中间打码（与额度页同一规则）。 */
    private fun maskAccount(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val at = t.indexOf('@')
        if (at > 0) {
            val local = t.substring(0, at)
            val domain = t.substring(at)
            val keep = if (local.length <= 2) 1 else 2
            return local.take(keep) + "***" + domain
        }
        if (t.length <= 2) return t.take(1) + "***"
        val keep = if (t.length <= 4) 1 else 2
        val suffix = if (t.length <= 4) "" else t.takeLast(1)
        return t.take(keep) + "***" + suffix
    }

    /** 发通知；返回 true = 已真正提交给系统（权限开启且 notify 未抛）。 */
    private fun notify(title: String, text: String): Boolean {
        return try {
            createChannel()
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                false
            } else {
                val note = NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(true)
                    .setLocalOnly(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setContentIntent(accountPi())
                    .build()
                @Suppress("MissingPermission")
                (ctx.getSystemService(NotificationManager::class.java)).notify(NOTIF_ID, note)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 点击通知 → 打开 App 的「账号额度」页（MainActivity 消费 EXTRA_PAGE）。requestCode 用 1004。 */
    private fun accountPi(): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_ACCOUNTS)
        }
        return PendingIntent.getActivity(
            ctx, NOTIF_ID, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, "magpie 额度提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "账号额度快用完或被限流时提醒一次"
                setShowBadge(true)
            }
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        /** 1001=网关常驻、1002=旧日志、1003=每日限额；额度提醒用独立的 1004。 */
        const val NOTIF_ID = 1004
        private const val CHANNEL_ID = "magpie_quota"
        private const val PREF = "magpie_quota_alerts"
        private const val KEY_LAST_CHECK = "last_check_ms"
        private const val THROTTLE_MS = 10 * 60_000L

        /** 429 用词边界，避免 "1429ms" 这类子串误伤。 */
        private val CODE_429 = Regex("\\b429\\b")

        @Volatile private var INSTANCE: QuotaWatcher? = null
        fun get(context: Context): QuotaWatcher = INSTANCE ?: synchronized(this) {
            INSTANCE ?: QuotaWatcher(context.applicationContext).also { INSTANCE = it }
        }
    }
}

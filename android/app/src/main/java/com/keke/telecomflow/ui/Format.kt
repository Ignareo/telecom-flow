package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.FlowItem
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

/**
 * 显示层唯一格式化出口（PLAN §9 显示口径；UI 与小组件共用，不许各算一套）。
 *
 * 规格 v1.6（按设计原型对齐，数值与单位之间留一个空格）：
 * - 流量：≥1GB → 两位小数去尾零 `77.31 GB` / `77.3 GB` / `7.23 GB` / `0 GB`；<1GB → 整数 MB `512 MB`；null → `—`
 * - 语音：整数 `6002 分钟`；null → `—`
 * - 金额：原样去尾零 `5175.1 元` / `0 元`；null/空串 → `—`
 * - 百分比：一位小数去尾零 `8.8%` / `9%`（`pctText`）；带符号一位小数 `+8.5%` / `-2.0%`（`signedPctText`）；null → `—`
 * - 短信剩余：整数 `100 条`；接口无该节点 → `运营商未提供`（不写 0）
 */
private const val DASH = "—"

/** 两位小数、去尾零；`0.00` → `0`。单位空格由各函数拼接处统一加。 */
private fun BigDecimal.trimmed(): String =
    setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

/**
 * 流量（KB 原值）：≥ 1024*1024 KB（=1GB）→ GB；否则 MB（四舍五入取整）。
 * 负数属防御路径，按 0 处理。
 */
fun Long?.flowText(): String {
    if (this == null) return DASH
    val kb = if (this < 0L) 0L else this
    val gbThreshold = 1024L * 1024L
    // 0 按规格显示 `0 GB`（不是 0 MB）：运营商给 0 就是「没有剩余」
    return if (kb == 0L || kb >= gbThreshold) {
        val gb = BigDecimal.valueOf(kb).divide(BigDecimal.valueOf(gbThreshold)).trimmed()
        "$gb GB"
    } else {
        val mb = BigDecimal.valueOf(kb).divide(BigDecimal.valueOf(1024), 0, RoundingMode.HALF_UP)
        "${mb.toPlainString()} MB"
    }
}

/** 兼容旧调用名：与 `flowText()` 同一实现（GB/MB 自适应）。 */
fun Long?.kbText(): String = flowText()

fun Long?.gbText(): String = flowText()

fun Int?.minuteText(): String = if (this == null) DASH else "${if (this < 0) 0 else this} 分钟"

/** 金额：接口原样字符串（元），去尾零后加「元」；null/空串 → `—`。 */
fun String?.yuanText(): String {
    if (this == null || this.isBlank()) return DASH
    val parsed = toBigDecimalOrNull()
    val body = if (parsed == null) trim() else parsed.trimmed()
    return "$body 元"
}

/** 用量占比：一位小数、去尾零（v1.6 原型口径）；`0.088` → `8.8%`，`0.09` → `9%`。 */
fun Double?.pctText(): String = if (this == null) DASH else
    BigDecimal.valueOf(this * 100).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "%"

/**
 * 带符号百分比（偏差）：`+8.5%` / `+0.0%` / `-2.0%`；null → `—`。
 *
 * 与 `pctText()` 同一口径，只有精度与符号不同。`Locale.ROOT` 固定点号小数，
 * 避免德语等区域把 `+8.5%` 写成 `+8,5%`（PLAN §9）。
 */
fun Double?.signedPctText(): String =
    if (this == null) DASH else String.format(Locale.ROOT, "%+.1f%%", this * 100)

/** 短信剩余（条）：接口没有短信节点时为 null → `运营商未提供`，不当 0 展示。 */
fun Int?.smsText(): String = if (this == null) "运营商未提供" else "$this 条"

/** 号码脱敏（原型口径）：保留前 3 与后 4，中间以 ` ···· ` 代替；不足 7 位原样返回。 */
fun String.maskPhone(): String {
    val t = trim()
    if (t.length < 7) return t
    return "${t.take(3)} ···· ${t.takeLast(4)}"
}

/** 专用流量行（原型口径）：两个值都有时给「已用 x / 剩余 y」，其余（含全缺）→ `—`。 */
fun specialFlowText(usedKb: Long?, remainKb: Long?): String =
    if (usedKb == null || remainKb == null) DASH
    else "已用 ${usedKb.flowText()} / 剩余 ${remainKb.flowText()}"

/**
 * 流量包明细单行文案（PLAN §9）：`已用 7.23GB ／ 剩余 77.30GB/84.53GB`。
 *
 * `leftTitleHh` / `rightTitleHh` / `rightTitleEnd` 都是接口原样字符串（带单位），这里只拼接不再格式化；
 * `rightTitleEnd` 缺失时不追加空格，也不出现字面量 `null`。
 */
fun FlowItem.detailLine(): String =
    "${leftTitle.ifBlank { DASH }} ${leftTitleHh.orEmpty()} ／ " +
        "${rightTitle.ifBlank { DASH }} ${rightTitleHh.orEmpty()}" +
        rightTitleEnd.orEmpty()

fun Instant?.agoText(now: Instant): String {
    val at = this ?: return "尚无数据"
    val elapsed = Duration.between(at, now)
    val minutes = elapsed.toMinutes()
    return when {
        minutes < 1L -> "刚刚更新"
        minutes < 60L -> "$minutes 分钟前"
        else -> "${minutes / 60} 小时前"
    }
}

// ---- 本机用量（PLAN §9 显示口径）：首页卡片与设置页诊断区共用，禁止在 Composable 里自拼单位 ----

/**
 * 带符号流量：`null → —`、`0 → 0 GB`、正 → `+1.2 GB`、负 → `-280 MB`。
 *
 * 内部复用 [flowText]，保证与账单/剩余同一口径；0 不带符号（`0 GB` 不是 `+0 GB`）。
 */
fun Long?.signedFlowText(): String {
    if (this == null) return DASH
    if (this == 0L) return 0L.flowText()
    val sign = if (this > 0L) "+" else "-"
    return sign + abs(this).flowText()
}

/**
 * 覆盖时长：`null → —`；`< 1 小时 → 不足 1 小时`；`< 24 小时 → N 小时`；
 * 否则 `N 天` 或 `N 天 M 小时`（M = 0 时省略）。负数属防御路径，按 0 处理。
 */
fun coverageText(hours: Long?): String {
    if (hours == null) return DASH
    val h = if (hours < 0L) 0L else hours
    if (h < 1L) return "不足 1 小时"
    if (h < 24L) return "$h 小时"
    val days = h / 24L
    val rest = h % 24L
    return if (rest == 0L) "$days 天" else "$days 天 $rest 小时"
}

/** 已过时长（「本月已过 X」）：与 [coverageText] 同规则，避免两套时长文案。 */
fun elapsedText(hours: Long?): String = coverageText(hours)



/** 对账阈值（KB → `30 MB` / `50 MB` / `100 MB`）：设置页档位标签与首页提示共用，禁止 UI 自拼单位。 */
fun Long?.thresholdText(): String = if (this == null) DASH else "${this / 1024} MB"


/**
 * Y 轴刻度标签：**只留数字、不带任何单位字符**（用户口径：`7` / `3.2` / `0`）。
 *
 * 数值语义为 GB：整数不带小数（`7` / `100`），非整数保留一位、去尾零（`3.2` / `0.5`），0 → `0`。
 * 轴列宽按这些标签自适应（上限 40dp），单位由上下文（本机月流量）隐含，不再展示。
 */
fun Long?.axisLabel(): String {
    if (this == null) return DASH
    val gb = BigDecimal.valueOf(this)
        .divide(BigDecimal.valueOf(1024L * 1024L), 1, RoundingMode.HALF_UP)
        .stripTrailingZeros()
    return gb.toPlainString()
}

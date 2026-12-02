package com.keke.telecomflow.ui

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/**
 * 显示层唯一格式化出口（PLAN §9 显示口径；UI 与小组件共用，不许各算一套）。
 *
 * 规格（与官方小程序同屏文案一致，数值与单位之间**不留空格**）：
 * - 流量：≥1GB → 两位小数去尾零 `77.31GB` / `77.3GB` / `7.23GB` / `0GB`；<1GB → 整数 MB `512MB`；null → `—`
 * - 语音：整数 `6002分钟`；null → `—`
 * - 金额：原样去尾零 `5175.1元` / `0元`；null → `—`
 * - 百分比：整数 `9%`；null → `—`
 */
private const val DASH = "—"

/** 两位小数、去尾零、无单位空格；`0.00` → `0`。 */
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
    // 0 按规格显示 `0GB`（不是 0MB）：运营商给 0 就是「没有剩余」
    return if (kb == 0L || kb >= gbThreshold) {
        val gb = BigDecimal.valueOf(kb).divide(BigDecimal.valueOf(gbThreshold)).trimmed()
        gb + "GB"
    } else {
        val mb = BigDecimal.valueOf(kb).divide(BigDecimal.valueOf(1024), 0, RoundingMode.HALF_UP)
        mb.toPlainString() + "MB"
    }
}

/** 兼容旧调用名：与 `flowText()` 同一实现（GB/MB 自适应）。 */
fun Long?.kbText(): String = flowText()

fun Long?.gbText(): String = flowText()

fun Int?.minuteText(): String = if (this == null) DASH else "${if (this < 0) 0 else this}分钟"

/** 金额：接口原样字符串（元），去尾零后加「元」；null/空串 → `—`。 */
fun String?.yuanText(): String {
    if (this == null || this.isBlank()) return DASH
    val parsed = toBigDecimalOrNull()
    val body = if (parsed == null) trim() else parsed.trimmed()
    return body + "元"
}

fun Double?.pctText(): String = if (this == null) DASH else "${(this * 100).roundToLong()}%"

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

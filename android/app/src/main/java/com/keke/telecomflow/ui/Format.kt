package com.keke.telecomflow.ui

import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/** 原值：接口明确给了 0 就显示 0；缺失显示「—」。 */
fun Long?.kbText(): String = if (this == null) "—" else "${this} KB"

/** 派生量：输入不齐（null）或总量为 0 时一律「—」。 */
fun Long?.gbText(): String = if (this == null) "—" else String.format("%.2f GB", this / 1024.0 / 1024.0)

fun Int?.minuteText(): String = if (this == null) "—" else "$this 分钟"

fun String?.yuanText(): String = this ?: "—"

fun Double?.pctText(): String = if (this == null) "—" else "${(this * 100).roundToLong()}%"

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

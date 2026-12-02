package com.keke.telecomflow.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** 与 PLAN §5.1 同一时区：中国无夏令时，结论全年稳定。 */
val CN_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** 手机号凯撒移位（PLAN §5.2）。 */
fun shift(value: String, delta: Int): String =
    value.map { ((it.code + delta) and 0xFFFF).toChar() }.joinToString("")

fun isQuietHours(now: Instant, enabled: Boolean = true, zone: ZoneId = CN_ZONE): Boolean {
    if (!enabled) return false
    val hour = ZonedDateTime.ofInstant(now, zone).hour
    return hour >= Consts.QUIET_START_HOUR && hour < Consts.QUIET_END_HOUR
}

/** 把一个落在静默期内的时刻移到下一个 07:00 边界。 */
fun nextQuietEnd(now: Instant, zone: ZoneId = CN_ZONE): Instant {
    val local = ZonedDateTime.ofInstant(now, zone)
    var end = local.toLocalDate().atTime(Consts.QUIET_END_HOUR, 0).atZone(zone)
    if (!end.isAfter(local)) end = end.plusDays(1)
    return end.toInstant()
}

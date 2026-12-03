package com.keke.telecomflow.core

import java.time.Duration

/** 全项目常量唯一出处；数值与 PLAN 附录口径一致（本文附录 B 是对照表）。 */
object Consts {

    // 周期
    const val DEFAULT_INTERVAL_MINUTES: Long = 15L
    val INTERVAL_OPTIONS_MINUTES: List<Long> = listOf(15L, 30L, 60L)

    // 闸门
    val DEBOUNCE: Duration = Duration.ofSeconds(30)
    val SCHEDULED_SKEW: Duration = Duration.ofSeconds(5)
    val MIN_ALARM_LEAD: Duration = Duration.ofSeconds(30)

    // 静默期（Asia/Shanghai 本地时间）
    const val QUIET_START_HOUR: Int = 0
    const val QUIET_END_HOUR: Int = 7

    // 快照与趋势
    const val SNAPSHOT_LIMIT: Int = 31
    val SNAPSHOT_MIN_GAP: Duration = Duration.ofHours(18)
    val SNAPSHOT_MAX_GAP: Duration = Duration.ofHours(30)
    const val TREND_REQUIRED_SNAPSHOTS: Int = 4
    const val TREND_FACTOR: Double = 1.5
    const val PLAN_CHANGE_BALANCE_KB: Long = 1024L
    const val PLAN_CHANGE_RATIO: Double = 0.05
    const val SECONDS_PER_DAY: Double = 86_400.0

    // 接收器预算与标识
    /** receiver 的 request 阶段 ≤7 s，给 finally 的 2 s 重排留出 goAsync ~10 s 的余量（F8）。 */
    const val RECEIVER_BUDGET_MS: Long = 7_000L
    const val RESCHEDULE_BUDGET_MS: Long = 2_000L
    const val ALARM_REQUEST_CODE: Int = 1001
    const val NOTIFICATION_ID: Int = 1001
    const val UNIQUE_WORK_ONCE: String = "refresh-once"
    const val UNIQUE_WORK_PERIODIC: String = "refresh-periodic"

    // 体积门禁
    const val APK_LIMIT_BYTES: Long = 6L * 1024L * 1024L   // 6291456
}

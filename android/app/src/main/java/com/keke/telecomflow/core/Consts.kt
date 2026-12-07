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

    // 小组件外观（PLAN §9）
    /** 卡片底色不透明度默认百分比（0–100）；只作用于底色，文字与图标恒全不透明。 */
    const val WIDGET_DEFAULT_OPACITY_PCT: Int = 85

    // 本机用量（PLAN §8「本机已用」本地数据源）
    /** nsm 入参：`ConnectivityManager.TYPE_MOBILE`（= 0），常量值直接内联避免 core 依赖 Android 类。 */
    const val NETWORK_TYPE_MOBILE_CELLULAR: Int = 0
    /** 单次采样的整段超时（官方说明可能耗时数秒，必须在工作线程调用）。 */
    val LOCAL_USAGE_SAMPLE_TIMEOUT: Duration = Duration.ofSeconds(8)
    /** 覆盖度三档：窗口起点到最早可读桶之间丢失 ≤ 该小时数，视为整月可读（桶边界误差）。 */
    const val LOST_TOLERANT_HOURS: Long = 2L
    /** 对账「一致」档默认阈值（50MB）：|本机 − 账单| ≤ 该值视为相同、采信账单、首页卡片不展示。 */
    const val RECONCILE_EQUAL_KB: Long = 50L * 1024L
    /** 设置页可选阈值（30 / 50 / 100 MB）；默认取 [RECONCILE_EQUAL_KB]。 */
    val RECONCILE_EQUAL_OPTIONS_KB: List<Long> = listOf(30L, 50L, 100L).map { it * 1024L }

    // 月底预测（PLAN §11.3）
    /** 速度窗口：近 N 个「完整日」（不含今天）。 */
    const val FORECAST_ROLLING_DAYS: Int = 7
    /** 可用完整日少于该值时不给预测（「本月初，暂不预测」）。 */
    const val FORECAST_MIN_FULL_DAYS: Int = 2
    /** 逐日采样的整段超时（一天一次 binder 调用，最多 31 次）。 */
    val LOCAL_DAILY_SAMPLE_TIMEOUT: Duration = Duration.ofSeconds(20)
    /** 本机每日用量的保留窗口（上月 + 本月，最多 62 条）。 */
    const val LOCAL_DAILY_KEEP_DAYS: Int = 62
    /** 存值超过该小时数未更新 → `displayable == Stale`（读数中断，但旧值仍展示）。 */
    const val LOCAL_USAGE_STALE_HOURS: Long = 24L

    // 「今天已用」补量段（PLAN §8.1 / §9 / §11.1）
    /** 当天窗口 `[00:00, endExclusive)` 单次采样的整段超时：按需探针路径，比月度采样更短。 */
    val TODAY_LOCAL_SAMPLE_TIMEOUT: Duration = Duration.ofSeconds(5)
    /** 首页探针最小刷新间隔（毫秒）：30s 重绘 tick 不会变成 30s 一次 binder。 */
    const val TODAY_LOCAL_MIN_REFRESH_MS: Long = 60_000L
    /** 补量段端点匹配的尾部容忍：`gapEnd` 与当天首条快照 `at` 之差超过它即判 `GAP_STALE`。 */
    val TODAY_GAP_TAIL_TOLERANCE: Duration = Duration.ofSeconds(60)

    // 体积门禁
    const val APK_LIMIT_BYTES: Long = 6L * 1024L * 1024L   // 6291456
}

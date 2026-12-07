package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.local.TodayUsage
import com.keke.telecomflow.local.TodayUsageGuard
import com.keke.telecomflow.local.TodayUsageSource

/**
 * 首页「今天已用」`ⓘ` 气泡文案的**唯一出处**（UI 只渲染字符串，不判断 `source` / `guard`），
 * 与 `LocalUsageDiffReasons` 同一套路：文案集中一处，单测断言这里。
 *
 * 纯本机口径（PLAN §9 / §11.1）下的三套口径文案：
 * - `LOCAL_WINDOW`（主路径）→ 本机读数，讲清「含免流/定向与双卡合并，可能与电信计费有差异」；
 * - `GAP_PLUS_BILL`（降级①）→ 本机暂不可读，说明是「首条快照前的本机量 + 账单增量」的估算；
 * - `BILL_DELTA`（降级②）→ 本机不可用，只有账单增量。
 *
 * 出不了数时**先看 `live.status` 再看 `guard`**：`compose` 的 `complete` 判定先于 status，
 * 「未授权 + 窗口跨重启」会落到 `LOCAL_PARTIAL`，只看 `guard` 会把「该去开权限」的诊断吞掉。
 */
internal object TodayUsageCaptions {

    // ---- 主路径（纯本机） ----
    const val LOCAL_WINDOW: String =
        "本机读数（今天 00:00 起）· 含免流/定向与双卡合并，可能与电信计费有差异"

    // ---- 降级①：本机补量段 + 账单增量 ----
    const val GAP_PLUS_BILL: String = "本机暂不可读 · 按今日首条快照前的本机量 + 账单增量估算"
    const val GAP_PLUS_BILL_CLAMPED: String =
        "本机暂不可读 · 按今日首条快照前的本机量 + 账单增量估算（已按当月累计上限显示）"
    const val GAP_PLUS_BILL_NO_ACCESS: String =
        "未授予「使用情况访问」：当前为本机补量 + 账单估算，开启后显示本机实时读数"

    // ---- 降级②：仅账单增量 ----
    const val BILL_DELTA: String = "本机不可用 · 仅用账单增量（自今日首次刷新起）"
    const val BILL_DELTA_FUTURE: String =
        "本机不可用 · 仅用账单增量（快照时刻异常，只用账单增量）"
    const val BILL_DELTA_NO_ACCESS: String =
        "未授予「使用情况访问」：当前仅用账单增量，开启后显示本机实时读数"

    // ---- 无读数诊断 ----
    const val LOCAL_NO_ACCESS: String =
        "未授予「使用情况访问」：去系统设置开启后可显示今日用量"
    const val LOCAL_UNSUPPORTED: String = "本机不支持使用情况统计"
    const val LOCAL_UNREADABLE: String = "本机读数不可得（读取失败或超时）"
    const val LOCAL_PARTIAL: String = "本机读数不可用（统计窗口跨重启，读数偏低）"
    const val LOCAL_ABSENT: String = "本机读数待采样"
    const val NO_CURRENT: String = "当前月累计缺失（接口未返回），暂不出数"
    const val BILL_DELTA_NEGATIVE: String = "账单增量异常（套餐重置或跨月），暂不出数"
}

/**
 * 今天已用的口径文案。
 *
 * @param liveStatus 首页探针最近一次的 `status`（探针未跑或读数为 null 时为 `null`）。
 */
internal fun todayUsageCaption(usage: TodayUsage, liveStatus: LocalUsageStatus?): String =
    when (usage.source) {
        TodayUsageSource.LOCAL_WINDOW -> TodayUsageCaptions.LOCAL_WINDOW

        TodayUsageSource.GAP_PLUS_BILL -> when {
            liveStatus == LocalUsageStatus.NO_USAGE_ACCESS -> TodayUsageCaptions.GAP_PLUS_BILL_NO_ACCESS
            usage.guard == TodayUsageGuard.CLAMPED_TO_MONTH -> TodayUsageCaptions.GAP_PLUS_BILL_CLAMPED
            else -> TodayUsageCaptions.GAP_PLUS_BILL
        }

        TodayUsageSource.BILL_DELTA -> when {
            liveStatus == LocalUsageStatus.NO_USAGE_ACCESS -> TodayUsageCaptions.BILL_DELTA_NO_ACCESS
            usage.guard == TodayUsageGuard.SNAPSHOT_IN_FUTURE -> TodayUsageCaptions.BILL_DELTA_FUTURE
            else -> TodayUsageCaptions.BILL_DELTA
        }

        TodayUsageSource.NONE -> noneCaption(usage.guard, liveStatus)
    }

/** 无读数时的诊断文案：权限 / 支持性优先于窗口完整度（NIT-3）。 */
private fun noneCaption(guard: TodayUsageGuard, liveStatus: LocalUsageStatus?): String {
    when (liveStatus) {
        LocalUsageStatus.NO_USAGE_ACCESS -> return TodayUsageCaptions.LOCAL_NO_ACCESS
        LocalUsageStatus.UNSUPPORTED -> return TodayUsageCaptions.LOCAL_UNSUPPORTED
        else -> Unit
    }
    return when (guard) {
        TodayUsageGuard.LOCAL_NO_ACCESS -> TodayUsageCaptions.LOCAL_NO_ACCESS
        TodayUsageGuard.LOCAL_UNSUPPORTED -> TodayUsageCaptions.LOCAL_UNSUPPORTED
        TodayUsageGuard.LOCAL_PARTIAL -> TodayUsageCaptions.LOCAL_PARTIAL
        TodayUsageGuard.LOCAL_UNREADABLE -> TodayUsageCaptions.LOCAL_UNREADABLE
        TodayUsageGuard.NO_CURRENT -> TodayUsageCaptions.NO_CURRENT
        TodayUsageGuard.BILL_DELTA_NEGATIVE -> TodayUsageCaptions.BILL_DELTA_NEGATIVE
        else -> TodayUsageCaptions.LOCAL_ABSENT
    }
}

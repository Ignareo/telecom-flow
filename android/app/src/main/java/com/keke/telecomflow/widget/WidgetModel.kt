package com.keke.telecomflow.widget

import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Instant

/**
 * 组件渲染输入的纯函数口径（PLAN §9 v2.0）：布局分支与取值在这里判定，
 * Glance 层（`FlowWidget`）只画模型，不做第二次分支。文案仍走 `ui/Format.kt`。
 *
 * 单测打这里：`showRefresh=false` 不渲染图标、`showToday=false` 退回单值布局、
 * 今日缺数据是 `null`（渲染层显示 `—`，禁止 0 兜底）。
 */
data class WidgetModel(
    /** 剩余通用流量（KB）：`summary?.commonBalanceKb`，null → 渲染 `—`。 */
    val remainKb: Long?,
    /** 上次成功刷新时刻：null → 渲染「尚无数据」。 */
    val fetchedAt: Instant?,
    /** 今日已用（KB）：`SnapshotRules.todayUsedKb()` 结果，null → 渲染 `—`，不是 0。 */
    val todayUsedKb: Long?,
    /** 双列布局开关（`widgetShowToday`）；false → 单值布局（主值 + 更新时间，无标签）。 */
    val showTodayColumn: Boolean,
    /** 刷新图标开关（`widgetShowRefresh`）；false → 信息区即全部可点区域。 */
    val showRefreshIcon: Boolean,
    /** 卡片底色不透明度百分比（0–100，默认 [Consts.WIDGET_DEFAULT_OPACITY_PCT]）；文字恒不透明。 */
    val opacityPct: Int,
)

/** [WidgetModel] 的唯一装配点；输入不齐不造 0（`null ≠ 0` 不变量）。 */
fun resolveWidgetModel(
    summary: FlowSummary?,
    settings: ScheduleState?,
    todayUsedKb: Long?,
): WidgetModel {
    val opacity = settings?.widgetOpacityPct ?: Consts.WIDGET_DEFAULT_OPACITY_PCT
    return WidgetModel(
        remainKb = summary?.commonBalanceKb,
        fetchedAt = summary?.fetchedAt,
        todayUsedKb = todayUsedKb,
        showTodayColumn = settings?.widgetShowToday ?: true,
        showRefreshIcon = settings?.widgetShowRefresh ?: true,
        opacityPct = opacity.coerceIn(0, 100),
    )
}

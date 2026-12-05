package com.keke.telecomflow.widget

import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.SnapshotRules
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * 组件渲染输入的纯函数口径（PLAN §9 v2.0）：断言落在 [WidgetModel] 状态上，
 * 不落在渲染文案上。Glance 层只画模型，这里就是组件布局分支的唯一权威用例。
 */
class WidgetModelTest {

    private val now: Instant = Instant.parse("2026-12-03T07:15:00Z")

    private fun summary(
        commonUsedKb: Long? = 8_000_000L,
        commonBalanceKb: Long? = 7_000_000L,
        fetchedAt: Instant = now.minusSeconds(60),
    ): FlowSummary = FlowSummary(
        phone = "<PHONE>",
        balanceYuan = null,
        voiceUsedMin = null,
        voiceTotalMin = null,
        voiceBalanceMin = null,
        commonUsedKb = commonUsedKb,
        commonBalanceKb = commonBalanceKb,
        commonOverKb = null,
        totalAmountUsedKb = null,
        totalAmountBalanceKb = null,
        totalAmountOverKb = null,
        specialUsedKb = null,
        specialBalanceKb = null,
        smsLeft = null,
        items = emptyList(),
        fetchedAt = fetchedAt,
    )

    @Test
    fun showRefreshFalse_modelHidesRefreshIcon() {
        val settings = ScheduleState(widgetShowRefresh = false)
        val model = resolveWidgetModel(summary(), settings, todayUsedKb = 100L)
        assertEquals(false, model.showRefreshIcon)
        // 图标隐藏不影响其余分支：双列照常、今日值照常
        assertEquals(true, model.showTodayColumn)
        assertEquals(100L, model.todayUsedKb)
    }

    @Test
    fun showTodayFalse_modelFallsBackToSingleValue() {
        val settings = ScheduleState(widgetShowToday = false)
        val model = resolveWidgetModel(summary(), settings, todayUsedKb = 100L)
        assertEquals(false, model.showTodayColumn)
        assertEquals(true, model.showRefreshIcon)
        // 单值布局仍携带数据：剩余与更新时间不因关列而丢失
        assertEquals(7_000_000L, model.remainKb)
        assertEquals(now.minusSeconds(60), model.fetchedAt)
    }

    @Test
    fun noTodaySnapshot_todayUsedKbStaysNull_notZero() {
        // 无当天快照：SnapshotRules 返回 null，模型原样携带 null（渲染层显示 —），禁止 0 兜底
        val model = resolveWidgetModel(
            summary = summary(),
            settings = ScheduleState(),
            todayUsedKb = SnapshotRules.todayUsedKb(
                snapshots = emptyList(),
                currentUsedKb = summary().commonUsedKb,
                today = now.atZone(CN_ZONE).toLocalDate(),
            ),
        )
        assertNull(model.todayUsedKb)
    }

    @Test
    fun settingsNull_defaultsApply() {
        // graph 未就绪 / 读取失败：模型走默认值（不透明度 85、双列、显示图标），不造 0
        val model = resolveWidgetModel(summary(), settings = null, todayUsedKb = null)
        assertEquals(Consts.WIDGET_DEFAULT_OPACITY_PCT, model.opacityPct)
        assertEquals(true, model.showTodayColumn)
        assertEquals(true, model.showRefreshIcon)
        assertNull(model.todayUsedKb)
    }

    @Test
    fun opacityOutOfRange_clampedToUnitInterval() {
        val high = resolveWidgetModel(summary(), ScheduleState(widgetOpacityPct = 120), null)
        val low = resolveWidgetModel(summary(), ScheduleState(widgetOpacityPct = -10), null)
        assertEquals(100, high.opacityPct)
        assertEquals(0, low.opacityPct)
    }

    @Test
    fun summaryNull_remainAndFetchedAtStayNull() {
        val model = resolveWidgetModel(null, ScheduleState(), todayUsedKb = null)
        assertNull(model.remainKb)
        assertNull(model.fetchedAt)
    }
}

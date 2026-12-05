package com.keke.telecomflow.ui

import com.keke.telecomflow.local.DailyUsageSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/**
 * 折线图数据窗口与断点（Stage B）：一天一个点、账单优先/本机兜底、来源交界与断档不连线。
 *
 * 断言落在 `TrendSeries` 返回的点/段结构上，不渲染、不读系统时钟。
 */
class TrendSeriesTest {

    private val now = Instant.parse("2026-12-04T13:05:00+08:00")

    private fun day(text: String): LocalDate = LocalDate.parse(text)

    private fun local(vararg pairs: Pair<String, Long>): Map<LocalDate, Long?> =
        pairs.associate { day(it.first) to it.second }

    // ---- 合并：账单优先、本机兜底、都缺不产点 ----

    @Test
    fun points_sameDayBothSources_billWins() {
        val points = TrendSeries.points(
            billDaily = mapOf(day("2026-12-02") to 900L),
            localDaily = local("2026-12-02" to 1_000L),
            range = ChartRange.MONTH,
            now = now,
        )
        assertEquals(1, points.size)
        assertEquals(900L, points.single().usedKb)
        assertEquals(DailyUsageSource.BILL, points.single().source)
    }

    @Test
    fun points_billMissing_usesLocal() {
        val points = TrendSeries.points(
            billDaily = mapOf(day("2026-12-02") to null),
            localDaily = local("2026-12-02" to 1_000L),
            range = ChartRange.MONTH,
            now = now,
        )
        assertEquals(DailyUsageSource.LOCAL, points.single().source)
        assertEquals(1_000L, points.single().usedKb)
    }

    @Test
    fun points_bothMissing_noPoint() {
        val points = TrendSeries.points(
            billDaily = mapOf(day("2026-12-02") to null),
            localDaily = mapOf(day("2026-12-02") to null),
            range = ChartRange.MONTH,
            now = now,
        )
        assertTrue("都缺的日子不补点、不补 0", points.isEmpty())
    }

    @Test
    fun monthRange_dropsPreviousMonthTail() {
        val points = TrendSeries.points(
            billDaily = mapOf(day("2026-11-30") to 111L, day("2026-12-01") to 222L),
            localDaily = emptyMap(),
            range = ChartRange.MONTH,
            now = now,
        )
        assertEquals(listOf(day("2026-12-01")), points.map { it.date })
    }

    @Test
    fun weekRange_takesLastSevenPoints() {
        val local = local(
            "2026-11-25" to 1L,
            "2026-11-26" to 2L,
            "2026-11-27" to 3L,
            "2026-11-28" to 4L,
            "2026-11-29" to 5L,
            "2026-11-30" to 6L,
            "2026-12-01" to 7L,
            "2026-12-02" to 8L,
            "2026-12-03" to 9L,
            "2026-12-04" to 10L,
        )
        val points = TrendSeries.points(emptyMap(), local, ChartRange.WEEK, now)
        assertEquals(7, points.size)
        assertEquals(day("2026-11-28"), points.first().date)
        assertEquals(day("2026-12-04"), points.last().date)
    }

    @Test
    fun points_areSortedByDate() {
        val points = TrendSeries.points(
            billDaily = mapOf(day("2026-12-03") to 30L),
            localDaily = local("2026-12-01" to 10L, "2026-12-02" to 20L),
            range = ChartRange.MONTH,
            now = now,
        )
        assertEquals(
            listOf(day("2026-12-01"), day("2026-12-02"), day("2026-12-03")),
            points.map { it.date },
        )
    }

    // ---- 断点：来源切换 / 日期断档 ----

    private fun point(date: String, kb: Long, source: DailyUsageSource) =
        TrendPoint(day(date), kb, source)

    @Test
    fun segments_sameSourceConsecutiveDays_areOneSegment() {
        val points = listOf(
            point("2026-12-01", 10L, DailyUsageSource.BILL),
            point("2026-12-02", 20L, DailyUsageSource.BILL),
        )
        assertEquals(1, TrendSeries.segments(points).size)
    }

    @Test
    fun segments_sourceSwitch_breaksLine() {
        val points = listOf(
            point("2026-12-01", 10L, DailyUsageSource.BILL),
            point("2026-12-02", 20L, DailyUsageSource.LOCAL),
        )
        val segments = TrendSeries.segments(points)
        assertEquals(2, segments.size)
        assertEquals(DailyUsageSource.BILL, segments[0].single().source)
        assertEquals(DailyUsageSource.LOCAL, segments[1].single().source)
    }

    @Test
    fun segments_dateGap_breaksLine() {
        val points = listOf(
            point("2026-12-01", 10L, DailyUsageSource.LOCAL),
            point("2026-12-03", 30L, DailyUsageSource.LOCAL),
        )
        assertEquals("缺口不插值、不补 0", 2, TrendSeries.segments(points).size)
    }

    @Test
    fun segments_singlePoint_isItsOwnSegment() {
        val segments = TrendSeries.segments(listOf(point("2026-12-04", 50L, DailyUsageSource.LOCAL)))
        assertEquals(1, segments.size)
        assertEquals(1, segments.single().size)
    }

    // ---- 点位均值（UI 不再自己求和） ----

    @Test
    fun averageKb_emptyPoints_isNull() {
        assertEquals(null, TrendSeries.averageKb(emptyList()))
    }

    @Test
    fun averageKb_isIntegerMeanOfPoints() {
        val points = listOf(
            point("2026-12-01", 100L, DailyUsageSource.BILL),
            point("2026-12-02", 200L, DailyUsageSource.BILL),
            point("2026-12-03", 301L, DailyUsageSource.LOCAL),
        )
        assertEquals(200L, TrendSeries.averageKb(points))   // (100+200+301)/3 向下取整
    }

    // ---- v2.3 当月 7 格网格：今天固定第 6 格、边界 clamp ----

    @Test
    fun monthChartWindow_fourthDay_noScrollTodayFourthSlot() {
        val window = TrendSeries.monthChartWindow(day("2026-12-04"))
        assertEquals(4, window.dayCount)
        assertEquals(3, window.todayIndex)
        assertEquals(0, window.maxScrollDays)
        assertEquals(0, window.defaultScrollDays)
    }

    @Test
    fun monthChartWindow_sixthDay_stillNoScroll() {
        val window = TrendSeries.monthChartWindow(day("2026-12-06"))
        assertEquals(6, window.dayCount)
        assertEquals(0, window.maxScrollDays)
        assertEquals(0, window.defaultScrollDays)
    }

    @Test
    fun monthChartWindow_eighthDay_scrollsSoTodayIsSixthSlot() {
        val window = TrendSeries.monthChartWindow(day("2026-12-08"))
        assertEquals(8, window.dayCount)
        assertEquals(2, window.maxScrollDays)
        assertEquals(2, window.defaultScrollDays)
        // 滚动 2 格后，今天(index 7) 落在可视区第 6 格(index 5)
        assertEquals(5, window.todayIndex - window.defaultScrollDays)
    }

    @Test
    fun monthChartWindow_monthEnd_scrollsWithOneEmptySlotOnRight() {
        val window = TrendSeries.monthChartWindow(day("2026-12-31"))
        assertEquals(31, window.dayCount)
        assertEquals(25, window.maxScrollDays)
        assertEquals(25, window.defaultScrollDays)
        assertEquals(5, window.todayIndex - window.defaultScrollDays)
    }

    // ---- 点选最近邻（等距取更早；空白取消） ----

    private fun slotX(dayOfMonth: Int, slot: Float = 10f): Float =
        (dayOfMonth - 0.5f) * slot   // scroll=0

    @Test
    fun nearestPoint_picksClosestByCoordinate() {
        val points = listOf(
            point("2026-12-01", 100L, DailyUsageSource.BILL),
            point("2026-12-03", 300L, DailyUsageSource.LOCAL),
        )
        val hit = TrendSeries.nearestPoint(points, { slotX(it.date.dayOfMonth) }, tapX = 26f, maxDistancePx = 5f)
        assertEquals(day("2026-12-03"), hit?.date)
    }

    @Test
    fun nearestPoint_tie_picksEarlierDate() {
        val points = listOf(
            point("2026-12-01", 100L, DailyUsageSource.BILL),
            point("2026-12-03", 300L, DailyUsageSource.BILL),
        )
        // day1 x=5、day3 x=25：tap 15 等距，取更早
        val hit = TrendSeries.nearestPoint(points, { slotX(it.date.dayOfMonth) }, tapX = 15f, maxDistancePx = 11f)
        assertEquals(day("2026-12-01"), hit?.date)
    }

    @Test
    fun nearestPoint_blankTap_returnsNull() {
        val points = listOf(point("2026-12-01", 100L, DailyUsageSource.BILL))
        assertNull(TrendSeries.nearestPoint(points, { slotX(it.date.dayOfMonth) }, tapX = 500f, maxDistancePx = 5f))
    }

    // ---- Y 轴最大值的「好读」取整（0 / max/2 / max 三档） ----

    @Test
    fun niceYMaxKb_threeFullDaysScenario_roundsTo7Gb() {
        val maxDayKb = 6_805_258L   // 12-01 ≈6.49GB
        // 好读值按 MB 取整：6646MB → 7000MB（轴标签 axisText 显示 "7 GB"）
        assertEquals(7_000L * 1024L, TrendSeries.niceYMaxKb(maxDayKb))
    }

    @Test
    fun niceYMaxKb_subGb_roundsToHundredsOfMb() {
        assertEquals(800L * 1024L, TrendSeries.niceYMaxKb(780_000L))   // 761.7MB → 800MB
    }

    @Test
    fun niceYMaxKb_justOverOneGb_roundsToFifteenHundredMb() {
        assertEquals(1_500L * 1024L, TrendSeries.niceYMaxKb(1_100_000L))  // 1075MB → 1500MB（显示 "2 GB"）
    }

    @Test
    fun niceYMaxKb_emptyOrZero_fallsBackTo1Mb() {
        assertEquals(1024L, TrendSeries.niceYMaxKb(0L))
    }
}

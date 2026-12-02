package com.keke.telecomflow.data

import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.DailySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * §3.6 快照规则：first-of-day 不可变、跨月清空、套餐变更清空、31 条裁剪、趋势门槛。
 *
 * 断言都落在**规则函数的返回值**上（Unchanged / Appended / Reset + 缓冲内容），
 * 这样 `SnapshotStore.record()` 只是把同一份结果落盘，不需要真 DataStore 也能证明语义。
 */
class SnapshotStoreTest {

    private val day = LocalDate.of(2026, 12, 2)
    private val at: Instant = Instant.parse("2026-12-02T04:05:06Z")

    private fun snap(
        date: LocalDate = day,
        used: Long = 7_000_000L,
        balance: Long = 80_000_000L,
        totalUsed: Long = 7_000_000L,
        at: Instant = this.at,
    ): DailySnapshot = DailySnapshot(date, at, used, balance, totalUsed)

    @Test
    fun firstOfDay_sameDate_keepsOriginal() {
        val original = snap(used = 1_000L, balance = 2_000L)
        val update = SnapshotRules.update(listOf(original), snap(used = 9_999L, balance = 1L))
        assertEquals(SnapshotUpdate.Unchanged, update)
    }

    @Test
    fun nextDay_appendsInAscendingOrder() {
        val first = snap(date = day)
        val second = snap(date = day.plusDays(1), used = 7_500_000L)
        val update = SnapshotRules.update(listOf(first), second)
        assertTrue(update is SnapshotUpdate.Appended)
        assertEquals(listOf(first, second), (update as SnapshotUpdate.Appended).snapshots)
    }

    @Test
    fun earlierDate_doesNotBreakAscendingOrder() {
        // R2：时间回拨（时区/系统时钟异常）→ 保持缓冲原样，不把旧日期插到末尾
        val newer = snap(date = day)                    // 缓冲最后一条 12-02
        val earlier = snap(date = day.minusDays(1))     // 迟到的 12-01
        assertEquals(SnapshotUpdate.Unchanged, SnapshotRules.update(listOf(newer), earlier))
    }

    @Test
    fun crossMonth_clearsBuffer() {
        val lastOfMonth = snap(date = LocalDate.of(2026, 11, 30))
        val firstOfNext = snap(date = LocalDate.of(2026, 12, 1))
        val update = SnapshotRules.update(listOf(lastOfMonth), firstOfNext)
        assertTrue(update is SnapshotUpdate.Reset)
        update as SnapshotUpdate.Reset
        assertEquals(ResetReason.CROSS_MONTH, update.reason)
        assertEquals(listOf(firstOfNext), update.snapshots)
    }

    @Test
    fun planChanged_balanceJump_clearsBuffer() {
        val previous = snap(date = day, used = 7_000_000L, balance = 80_000_000L)
        // 余额跳增 > 1024 KB 且用量未下降 → 判为套餐变更
        val current = snap(date = day.plusDays(1), used = 7_000_000L, balance = 80_002_000L)
        val update = SnapshotRules.update(listOf(previous), current)
        assertTrue(update is SnapshotUpdate.Reset)
        assertEquals(ResetReason.PLAN_CHANGED, (update as SnapshotUpdate.Reset).reason)
    }

    @Test
    fun planChanged_ratioOverFivePercent_clearsBuffer() {
        val previous = snap(date = day, used = 1_000_000L, balance = 9_000_000L)   // total 10M
        // 总量变化 10%：用量 1M→2M（余额不涨），比率 10% > 5%
        val current = snap(date = day.plusDays(1), used = 2_000_000L, balance = 9_000_000L)
        assertTrue(SnapshotRules.planChanged(previous, current))
    }

    @Test
    fun planChanged_noChange_false() {
        val previous = snap(date = day, used = 1_000_000L, balance = 9_000_000L)
        val current = snap(date = day.plusDays(1), used = 1_200_000L, balance = 9_000_000L)
        assertFalse(SnapshotRules.planChanged(previous, current))
    }

    @Test
    fun planChanged_previousTotalZero_doesNotDivideByZero() {
        val previous = snap(date = day, used = 0L, balance = 0L)
        val current = snap(date = day.plusDays(1), used = 0L, balance = 2_000_000L)
        // 余额跳增分支命中（>1024KB 且用量未降），不进入百分比分支也不会 NaN
        assertTrue(SnapshotRules.planChanged(previous, current))
        val noJump = snap(date = day.plusDays(1), used = 0L, balance = 512L)
        assertFalse(SnapshotRules.planChanged(previous, noJump))
    }

    @Test
    fun buffer_neverExceeds31_withinOneMonth() {
        // 12-01 起连续 31 天（同月最长）：全部追加，缓冲恰好 31 条，不超上限
        var buffer = emptyList<DailySnapshot>()
        var date = LocalDate.of(2026, 12, 1)
        repeat(Consts.SNAPSHOT_LIMIT) { index ->
            val incoming = snap(date = date, used = 1_000L + index)
            buffer = when (val update = SnapshotRules.update(buffer, incoming)) {
                SnapshotUpdate.Unchanged -> buffer
                is SnapshotUpdate.Appended -> update.snapshots
                is SnapshotUpdate.Reset -> update.snapshots
            }
            date = date.plusDays(1)
        }
        assertEquals(Consts.SNAPSHOT_LIMIT, buffer.size)
        assertEquals(LocalDate.of(2026, 12, 1), buffer.first().date)
        assertEquals(LocalDate.of(2026, 12, 31), buffer.last().date)
    }

    @Test
    fun crossMonth_winsOverAppend() {
        // 31 条已满后再跨月：清空为 1 条（重置优先级高于「丢最旧」）
        val full = (0 until Consts.SNAPSHOT_LIMIT).map { index ->
            snap(date = LocalDate.of(2026, 12, 1).plusDays(index.toLong()), used = 1_000L + index)
        }
        val update = SnapshotRules.update(full, snap(date = LocalDate.of(2027, 1, 1)))
        assertTrue(update is SnapshotUpdate.Reset)
        assertEquals(ResetReason.CROSS_MONTH, (update as SnapshotUpdate.Reset).reason)
        assertEquals(1, update.snapshots.size)
    }

    // ---- 趋势（§3.6）：4 条快照 = 3 个连续有效日差 ----

    private fun series(dailyUsedKb: Long, start: LocalDate = day): List<DailySnapshot> {
        var used = 0L
        var at = Instant.parse("2026-12-02T00:30:00Z")
        return (0..3).map { index ->
            used += dailyUsedKb
            at = at.plus(Duration.ofDays(1))
            DailySnapshot(start.plusDays(index.toLong()), at, used, 90_000_000L - used, used)
        }
    }

    @Test
    fun trend_insufficientBelowFourSnapshots() {
        val view = SnapshotRules.trendWarning(series(2_000_000L).take(3), dailyAllowanceKb = 1_000_000.0)
        assertEquals(TrendLevel.INSUFFICIENT, view.level)
        assertTrue(view.days.isEmpty())
    }

    @Test
    fun trend_highWhenAllThreeDaysAboveFactor() {
        val view = SnapshotRules.trendWarning(series(2_000_000L), dailyAllowanceKb = 1_000_000.0)
        assertEquals(TrendLevel.HIGH, view.level)     // 2M > 1.5 × 1M
        assertEquals(3, view.days.size)
    }

    @Test
    fun trend_normalWhenAnyDayBelowFactor() {
        // 日均 2M，但判定阈值取 2M × 1.5 = 3M：3 天都低于阈值 → NORMAL
        val view = SnapshotRules.trendWarning(series(2_000_000L), dailyAllowanceKb = 2_000_000.0)
        assertEquals(TrendLevel.NORMAL, view.level)
    }

    @Test
    fun trend_unknownAllowance() {
        val view = SnapshotRules.trendWarning(series(2_000_000L), dailyAllowanceKb = null)
        assertEquals(TrendLevel.UNKNOWN, view.level)
        assertEquals(3, view.days.size)
    }

    @Test
    fun trend_nonConsecutiveDays_insufficient() {
        val gaps = series(2_000_000L).let { list ->
            list.mapIndexed { index, snap -> if (index >= 2) snap.copy(date = snap.date.plusDays(1)) else snap }
        }
        assertEquals(TrendLevel.INSUFFICIENT, SnapshotRules.trendWarning(gaps, 1_000_000.0).level)
    }

    @Test
    fun trend_zeroDelta_insufficient() {
        val flat = series(0L)
        assertEquals(TrendLevel.INSUFFICIENT, SnapshotRules.trendWarning(flat, 1_000_000.0).level)
    }
}

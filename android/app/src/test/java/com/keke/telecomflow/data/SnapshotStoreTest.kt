package com.keke.telecomflow.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.DailySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * §3.6 快照规则：first-of-day 不可变、跨月清空、套餐变更清空、31 条裁剪、趋势门槛。
 *
 * 规则断言落在 [SnapshotRules.update] 的返回值上；`record()` 的落盘断言走真实
 * `PreferenceDataStoreFactory`，落在 `daily.preferences_pb` 的**字节**与 mtime 上（F9）。
 */
class SnapshotStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var scope: CoroutineScope? = null
    private lateinit var file: File

    @After
    fun tearDown() {
        scope?.let { active -> runBlocking { active.coroutineContext[Job]?.cancelAndJoin() } }
    }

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

    // ---- F9：Unchanged 不改键值（落在真实 preferences_pb 字节与 mtime 上） ----

    @Test
    fun record_secondSameDay_returnsUnchanged_andKeepsFileBytesAndMtime() = runBlocking {
        val store = newStore()
        val first = snap()
        assertEquals(SnapshotUpdate.Appended(listOf(first)), store.record(first))

        val bytesBefore = file.readBytes()
        val mtimeBefore = file.lastModified()
        assertTrue("首次 record 必须真的落盘", bytesBefore.isNotEmpty())

        Thread.sleep(40)   // 让「未发生写」可以从 mtime 上观测出来
        val second = snap(used = 99_999_999L, balance = 1L, at = at.plusSeconds(1))

        assertEquals(SnapshotUpdate.Unchanged, store.record(second))

        // 执行前后状态断言：文件字节逐字节相同、mtime 未被改写、内存缓冲仍是 first-of-day 原值
        assertArrayEquals(bytesBefore, file.readBytes())
        assertEquals(mtimeBefore, file.lastModified())
        assertEquals(listOf(first), store.read())
    }

    @Test
    fun record_nextDay_appends_andRewritesFile() = runBlocking {
        val store = newStore()
        val first = snap()
        store.record(first)
        val bytesBefore = file.readBytes()

        val second = snap(date = day.plusDays(1), used = 7_100_000L, at = at.plus(Duration.ofDays(1)))
        val update = store.record(second)

        assertTrue(update is SnapshotUpdate.Appended)
        assertEquals(listOf(first, second), (update as SnapshotUpdate.Appended).snapshots)
        assertFalse("正常追加必须改写文件（防止把正常写也跳过）", bytesBefore.contentEquals(file.readBytes()))
        assertEquals(listOf(first, second), store.read())
    }

    @Test
    fun record_crossMonth_resets_andRewritesFile() = runBlocking {
        val store = newStore()
        val monthEnd = snap(date = LocalDate.of(2026, 11, 30), at = Instant.parse("2026-11-30T04:05:06Z"))
        store.record(monthEnd)
        val bytesBefore = file.readBytes()

        val firstOfNext = snap(date = LocalDate.of(2026, 12, 1), at = Instant.parse("2026-12-01T00:30:00Z"))
        val update = store.record(firstOfNext)

        assertTrue(update is SnapshotUpdate.Reset)
        update as SnapshotUpdate.Reset
        assertEquals(ResetReason.CROSS_MONTH, update.reason)
        assertEquals(listOf(firstOfNext), update.snapshots)
        assertFalse("跨月重置必须改写文件", bytesBefore.contentEquals(file.readBytes()))
        assertEquals(listOf(firstOfNext), store.read())
    }

    @Test
    fun record_planChanged_resets_andRewritesFile() = runBlocking {
        val store = newStore()
        val previous = snap(date = day, used = 7_000_000L, balance = 80_000_000L)
        store.record(previous)
        val bytesBefore = file.readBytes()

        // 余额跳增 > 1024 KB 且用量未下降 → 套餐变更（同 SnapshotRules 口径）
        val changed = snap(
            date = day.plusDays(1),
            used = 7_000_000L,
            balance = 80_002_000L,
            at = at.plus(Duration.ofDays(1)),
        )
        val update = store.record(changed)

        assertTrue(update is SnapshotUpdate.Reset)
        update as SnapshotUpdate.Reset
        assertEquals(ResetReason.PLAN_CHANGED, update.reason)
        assertEquals(listOf(changed), update.snapshots)
        assertFalse("套餐变更重置必须改写文件", bytesBefore.contentEquals(file.readBytes()))
        assertEquals(listOf(changed), store.read())
    }

    /** 真实 DataStore：断言落在 `daily.preferences_pb` 上，而不是被包装函数自己的返回值。 */
    private fun newStore(): SnapshotStore {
        val active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = active
        file = File(folder.newFolder(), "daily.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = active, produceFile = { file })
        return SnapshotStore(dataStore = dataStore)
    }

    // ---- 今日读数与折线图派生（首页新口径） ----

    @Test
    fun todayUsedKb_noSnapshotToday_returnsNull() {
        val yesterday = snap(date = day.minusDays(1), used = 7_000_000L)
        assertEquals(null, SnapshotRules.todayUsedKb(listOf(yesterday), 7_500_000L, day))
    }

    @Test
    fun todayUsedKb_diffFromTodayBaseline() {
        val today = snap(date = day, used = 7_000_000L)
        assertEquals(500_000L, SnapshotRules.todayUsedKb(listOf(today), 7_500_000L, day))
    }

    @Test
    fun todayUsedKb_currentMissing_returnsNull() {
        val today = snap(date = day, used = 7_000_000L)
        assertEquals(null, SnapshotRules.todayUsedKb(listOf(today), null, day))
    }

    @Test
    fun todayUsedKb_negativeDelta_returnsNull() {
        // 套餐重置 / 补卡：累计回退，不显示负数，也不当 0
        val today = snap(date = day, used = 9_000_000L)
        assertEquals(null, SnapshotRules.todayUsedKb(listOf(today), 8_000_000L, day))
    }

    @Test
    fun dailyUsageKb_continuousDays_onlyPositiveDeltas() {
        val d1 = snap(date = day.minusDays(2), used = 100L)
        val d2 = snap(date = day.minusDays(1), used = 250L)
        val d3 = snap(date = day, used = 400L)
        val usage = SnapshotRules.dailyUsageKb(listOf(d1, d2, d3), days = 3)
        assertEquals(2, usage.size)
        assertEquals(150L, usage[0].usedKb)
        assertEquals(day.minusDays(1), usage[0].date)
        assertEquals(150L, usage[1].usedKb)
    }

    @Test
    fun dailyAverageKb_meanOfPositiveDeltas() {
        val d1 = snap(date = day.minusDays(2), used = 100L)
        val d2 = snap(date = day.minusDays(1), used = 250L)
        val d3 = snap(date = day, used = 500L)
        assertEquals(200L, SnapshotRules.dailyAverageKb(listOf(d1, d2, d3), days = 3)) // (150+250)/2
    }

    @Test
    fun dailyAverageKb_noPoints_returnsNull() {
        assertEquals(null, SnapshotRules.dailyAverageKb(listOf(snap(date = day)), days = 7))
    }

    @Test
    fun dailyUsageKb_gapInDates_skipsBrokenPair() {
        val d1 = snap(date = day.minusDays(3), used = 100L)
        val d2 = snap(date = day, used = 400L)              // 断 2 天
        val usage = SnapshotRules.dailyUsageKb(listOf(d1, d2), days = 7)
        assertTrue(usage.isEmpty())
    }
}

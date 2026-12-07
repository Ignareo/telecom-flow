package com.keke.telecomflow.local

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * 补量段的判据与落盘编排：`matchesDay` / `decide`（design §8.2）+ 写侧表 D 的采不采（§8.4）。
 *
 * 断言全部落在**纯函数返回值**与**注入记录的入参**上：不依赖日志、不依赖真实 DataStore
 * （字节级零写断言的落盘面在 `TodayLocalGapStoreTest`）。
 */
class TodayLocalGapRulesTest {

    private val today: LocalDate = LocalDate.of(2026, 12, 7)
    private val dayStart: Instant = today.atStartOfDay(CN_ZONE).toInstant()
    private val firstAt: Instant = Instant.parse("2026-12-06T23:53:40.618Z")
    private val now: Instant = Instant.parse("2026-12-07T00:37:07Z")

    private fun snapshot(
        at: Instant = firstAt,
        date: LocalDate = today,
        usedKb: Long = 11_628_584L,
    ): DailySnapshot = DailySnapshot(
        date = date,
        at = at,
        commonUsedKb = usedKb,
        commonBalanceKb = 3_000_000L,
        totalAmountUsedKb = 12_000_000L,
    )

    private fun gap(
        date: LocalDate = today,
        start: Instant = dayStart,
        end: Instant = firstAt,
        usedKb: Long = 224_130L,
        status: LocalUsageStatus = LocalUsageStatus.OK,
        sampledAt: Instant = firstAt,
    ): TodayLocalGap = TodayLocalGap(
        date = date,
        gapStart = start,
        gapEnd = end,
        usedKb = usedKb,
        status = status,
        sampledAt = sampledAt,
    )

    private fun sample(
        usedKb: Long? = 224_130L,
        complete: Boolean = true,
        status: LocalUsageStatus = LocalUsageStatus.OK,
        windowStart: Instant = dayStart,
        windowEnd: Instant = firstAt,
        sampledAt: Instant = now,
    ): TodayLocalUsage = TodayLocalUsage(
        sampledAt = sampledAt,
        windowStart = windowStart,
        windowEnd = windowEnd,
        usedKb = usedKb,
        coveredFrom = windowStart,
        coverageHours = 7L,
        complete = complete,
        status = status,
    )

    // ================= matchesDay：5 例 =================

    @Test
    fun matchesDay_sameDaySameEndpoint_matches() {
        assertTrue(TodayLocalGapRules.matchesDay(snapshot(), gap()))
    }

    @Test
    fun matchesDay_otherDay_doesNotMatch() {
        assertFalse(TodayLocalGapRules.matchesDay(snapshot(), gap(date = today.minusDays(1))))
    }

    @Test
    fun matchesDay_gapStartNotDayStart_doesNotMatch() {
        assertFalse(
            TodayLocalGapRules.matchesDay(
                snapshot(),
                gap(start = dayStart.plusSeconds(60)),
            ),
        )
    }

    @Test
    fun matchesDay_gapEndAfterFirstAt_doesNotMatch_noDoubleCountWithBill() {
        assertFalse(
            TodayLocalGapRules.matchesDay(
                snapshot(),
                gap(end = firstAt.plusSeconds(1)),
            ),
        )
    }

    @Test
    fun matchesDay_nanosecondFirstAt_matchesAfterMillisTruncation() {
        // 落盘序列化截到毫秒；首条快照带纳秒时仍必须匹配（R5 的回归用例）
        val withNanos = Instant.parse("2026-12-06T23:53:40.618123456Z")
        assertTrue(
            TodayLocalGapRules.matchesDay(
                snapshot(at = withNanos),
                gap(end = Instant.parse("2026-12-06T23:53:40.618Z")),
            ),
        )
    }

    @Test
    fun matchesDay_tailWithinTolerance_matches_andBeyondDoesNot() {
        val tolerance = Consts.TODAY_GAP_TAIL_TOLERANCE
        val atBoundary = firstAt.minus(tolerance)
        assertTrue(
            TodayLocalGapRules.matchesDay(snapshot(), gap(end = atBoundary)),
        )
        assertFalse(
            TodayLocalGapRules.matchesDay(
                snapshot(),
                gap(end = atBoundary.minus(Duration.ofSeconds(1))),
            ),
        )
    }

    // ================= decide：Recorded / Kept 全格 =================

    @Test
    fun decide_noStored_recorded() {
        assertEquals(LocalUsageWrite.Recorded, TodayLocalGapRules.decide(null, gap()))
    }

    @Test
    fun decide_sameDaySameEndpoint_kept() {
        // D10：同日同端点已落 → 零写（同日不重采、不重复累加）
        assertEquals(
            LocalUsageWrite.Kept,
            TodayLocalGapRules.decide(gap(), gap()),
        )
        assertEquals(
            LocalUsageWrite.Kept,
            TodayLocalGapRules.decide(gap(usedKb = 1L), gap(usedKb = 224_130L)),
        )
    }

    @Test
    fun decide_untrustedStatus_kept_evenWithZeroValue() {
        // N18 ①：读数不可信一律零写（不写 0、不擦除旧值）
        for (status in listOf(
            LocalUsageStatus.NO_USAGE_ACCESS,
            LocalUsageStatus.ERROR,
            LocalUsageStatus.UNSUPPORTED,
        )) {
            assertEquals(
                "status=$status",
                LocalUsageWrite.Kept,
                TodayLocalGapRules.decide(null, gap(status = status)),
            )
        }
    }

    @Test
    fun decide_crossDayStored_recorded_overwritesOldDay() {
        // D11：跨日残留无价值 → 覆盖
        assertEquals(
            LocalUsageWrite.Recorded,
            TodayLocalGapRules.decide(gap(date = today.minusDays(1)), gap()),
        )
    }

    @Test
    fun decide_sameDayButEndpointDrift_recorded_repairBranch() {
        // D12：同日但端点更晚（补齐）→ 覆盖
        assertEquals(
            LocalUsageWrite.Recorded,
            TodayLocalGapRules.decide(
                gap(end = firstAt.minusSeconds(120)),
                gap(end = firstAt),
            ),
        )
    }

    @Test
    fun decide_invertedWindow_kept_defensive() {
        assertEquals(
            LocalUsageWrite.Kept,
            TodayLocalGapRules.decide(null, gap(start = firstAt, end = dayStart)),
        )
    }

    // ================= 写侧表 D：采不采（orchestration） =================

    private class Calls(var sampleCalls: Int = 0, var recordCalls: Int = 0) {
        var lastEnd: Instant? = null
        var recorded: TodayLocalGap? = null
    }

    private fun calls(): Calls = Calls()

    private suspend fun runGap(
        calls: Calls,
        snapshots: List<DailySnapshot>,
        stored: TodayLocalGap? = null,
        sample: TodayLocalUsage = sample(),
        recordResult: LocalUsageWrite? = null,
        at: Instant = now,
    ): TodayLocalGap? = recordTodayGap(
        now = at,
        snapshots = snapshots,
        stored = stored,
        sampleToday = { endExclusive ->
            calls.sampleCalls += 1
            calls.lastEnd = endExclusive
            sample
        },
        record = { incoming ->
            calls.recordCalls += 1
            calls.recorded = incoming
            recordResult ?: LocalUsageWrite.Recorded
        },
    )

    @Test
    fun d13_noSnapshotToday_noSamplingAtAll() = runBlocking {
        val calls = calls()
        assertNull(runGap(calls, snapshots = emptyList()))
        assertEquals("无当天快照必须零 binder", 0, calls.sampleCalls)
        assertEquals(0, calls.recordCalls)
    }

    @Test
    fun d14_futureFirstSnapshot_noSampling() = runBlocking {
        val calls = calls()
        assertNull(runGap(calls, snapshots = listOf(snapshot(at = now.plusSeconds(60)))))
        assertEquals(0, calls.sampleCalls)
        assertEquals(0, calls.recordCalls)
    }

    @Test
    fun d10_sameDayGapAlreadyStored_zeroBinderZeroWrite() = runBlocking {
        // 反向断言 1：同日第二次刷新不重复累加 —— 连采样器都不碰
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()), stored = gap())
        assertNull(result)
        assertEquals(0, calls.sampleCalls)
        assertEquals(0, calls.recordCalls)
    }

    @Test
    fun d10b_storedSameDayButLaterEndpoint_stillZeroWrite() = runBlocking {
        // `stored.gapEnd >= f.at`：同日已有更晚端点 → 同样不重采
        val calls = calls()
        assertNull(runGap(calls, snapshots = listOf(snapshot()), stored = gap(end = firstAt.plusSeconds(30))))
        assertEquals(0, calls.sampleCalls)
    }

    @Test
    fun d1_firstSnapshotOfDay_samplesIntoWindowEndingAtFirstAt() = runBlocking {
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()))
        assertEquals(1, calls.sampleCalls)
        assertEquals("窗口末端必须是首条快照时刻（毫秒截断）", firstAt, calls.lastEnd)
        assertEquals(1, calls.recordCalls)
        assertEquals(today, result?.date)
        assertEquals(dayStart, result?.gapStart)
        assertEquals(firstAt, result?.gapEnd)
        assertEquals(224_130L, result?.usedKb)
        assertEquals(LocalUsageStatus.OK, result?.status)
    }

    @Test
    fun d2_realZeroReading_recordsZero() = runBlocking {
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()), sample = sample(usedKb = 0L))
        assertEquals(0L, result?.usedKb)
        assertEquals(1, calls.recordCalls)
    }

    @Test
    fun d3_restartTruncated_notRecorded() = runBlocking {
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()), sample = sample(complete = false))
        assertNull("窗口跨开机点时不得落偏低的数", result)
        assertEquals(0, calls.recordCalls)
    }

    @Test
    fun d5_d7_d9_nullReading_notRecorded() = runBlocking {
        for (status in listOf(LocalUsageStatus.ERROR, LocalUsageStatus.NO_USAGE_ACCESS, LocalUsageStatus.UNSUPPORTED)) {
            val calls = calls()
            val result = runGap(
                calls,
                snapshots = listOf(snapshot()),
                sample = sample(usedKb = null, status = status),
            )
            assertNull("status=$status 不得落盘", result)
            assertEquals(0, calls.recordCalls)
        }
    }

    @Test
    fun d8_storeKept_reportsNull() = runBlocking {
        // 存储层判 Kept（例如同日端点已存在）时，编排层不得把它当成「已落盘」
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()), recordResult = LocalUsageWrite.Kept)
        assertNull(result)
        assertEquals(1, calls.recordCalls)
    }

    @Test
    fun d11_crossDayStored_recordsToday_andClearsOldDay() = runBlocking {
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()), stored = gap(date = today.minusDays(1)))
        assertEquals(1, calls.sampleCalls)
        assertEquals(today, result?.date)
        assertEquals(1, calls.recordCalls)
    }

    @Test
    fun d12_sameDayStaleEndpoint_repairsWithFirstAt() = runBlocking {
        val calls = calls()
        val result = runGap(calls, snapshots = listOf(snapshot()), stored = gap(end = firstAt.minusSeconds(120)))
        assertEquals(1, calls.sampleCalls)
        assertEquals(firstAt, result?.gapEnd)
    }

    @Test
    fun d15_firstSnapshotAtMidnight_zeroLengthWindow_realZero() = runBlocking {
        val atMidnight = snapshot(at = dayStart)
        val calls = calls()
        var windowEnd: Instant? = null
        val result = recordTodayGap(
            now = now,
            snapshots = listOf(atMidnight),
            stored = null,
            sampleToday = { endExclusive ->
                windowEnd = endExclusive
                sample(usedKb = 0L, windowStart = dayStart, windowEnd = endExclusive, status = LocalUsageStatus.EMPTY_WINDOW)
            },
            record = { incoming ->
                calls.recordCalls += 1
                calls.recorded = incoming
                LocalUsageWrite.Recorded
            },
        )
        assertEquals(dayStart, windowEnd)
        assertEquals(dayStart, result?.gapEnd)
        assertEquals(0L, result?.usedKb)
        assertEquals(LocalUsageStatus.EMPTY_WINDOW, result?.status)
    }

    @Test
    fun d16_samplingThrows_isSwallowedByQuietWrapper_andReturnsNull() = runBlocking {
        var recorded = 0
        val result = recordTodayGapQuietly(
            now = now,
            readSnapshots = { listOf(snapshot()) },
            readStored = { null },
            sampleToday = { throw IllegalStateException("nsm boom") },
            record = { recorded += 1; LocalUsageWrite.Recorded },
        )
        assertNull(result)
        assertEquals(0, recorded)
    }

    @Test
    fun d16b_readThrows_isSwallowedToo() = runBlocking {
        val result = recordTodayGapQuietly(
            now = now,
            readSnapshots = { throw IllegalStateException("datastore boom") },
            readStored = { null },
            sampleToday = { error("must not sample") },
            record = { error("must not record") },
        )
        assertNull(result)
    }

    @Test
    fun cancellation_isNeverSwallowed() {
        // N15 / 修正 1：CancellationException 必须上抛，禁止 runCatching 吞掉
        assertThrows(CancellationException::class.java) {
            runBlocking {
                recordTodayGapQuietly(
                    now = now,
                    readSnapshots = { listOf(snapshot()) },
                    readStored = { null },
                    sampleToday = { throw CancellationException("cancelled") },
                    record = { LocalUsageWrite.Recorded },
                )
            }
        }
    }
}

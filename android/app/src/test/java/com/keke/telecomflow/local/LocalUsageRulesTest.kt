package com.keke.telecomflow.local

import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/**
 * 写不写 / 显示不显示（契约格 R1–R11；M1 / M2 / M3 / M7 / M11 / M25）。
 *
 * 断言全部落在返回值与存值上，不落在日志或文案上；`Kept` 的语义是「该键零写」。
 */
class LocalUsageRulesTest {

    private val now = Instant.parse("2026-12-04T13:05:00+08:00")
    private val decStart = Instant.parse("2026-12-01T00:00:00+08:00")
    private val novStart = Instant.parse("2026-11-01T00:00:00+08:00")

    private fun snap(
        status: LocalUsageStatus = LocalUsageStatus.OK,
        usedKb: Long? = 1_000L,
        windowStart: Instant = decStart,
        sampledAt: Instant = now,
    ): LocalUsageSnapshot = LocalUsageSnapshot(
        sampledAt = sampledAt,
        windowStart = windowStart,
        windowEnd = sampledAt,
        usedKb = usedKb,
        coveredFrom = windowStart,
        coverageHours = 26L,
        status = status,
    )

    // ---- decide（R1–R7） ----

    @Test
    fun r1_noStored_okReading_isRecorded() {
        assertEquals(
            LocalUsageWrite.Recorded,
            LocalUsageRules.decide(null, snap(usedKb = 1_234L), now),
        )
    }

    @Test
    fun r2_noStored_noAccess_isKept() {
        assertEquals(
            LocalUsageWrite.Kept,
            LocalUsageRules.decide(null, snap(LocalUsageStatus.NO_USAGE_ACCESS, usedKb = null), now),
        )
    }

    @Test
    fun r3_okStored_errorReading_keepsOldValue() {
        val stored = snap(usedKb = 1_000L)
        assertEquals(
            LocalUsageWrite.Kept,
            LocalUsageRules.decide(stored, snap(LocalUsageStatus.ERROR, usedKb = null), now),
        )
    }

    @Test
    fun r4_emptyWindowWithRealZero_overwrites() {
        // 真 0（窗口被开机完整覆盖）允许覆盖：EMPTY_WINDOW + usedKb=0 是可信读数
        val stored = snap(usedKb = 1_000L)
        assertEquals(
            LocalUsageWrite.Recorded,
            LocalUsageRules.decide(stored, snap(LocalUsageStatus.EMPTY_WINDOW, usedKb = 0L), now),
        )
    }

    @Test
    fun r5_emptyWindowWithoutZero_isKept() {
        // M7：移动数据关 / 空桶但窗口未完整覆盖 → 不写 0、不清空旧值
        val stored = snap(usedKb = 1_000L)
        assertEquals(
            LocalUsageWrite.Kept,
            LocalUsageRules.decide(stored, snap(LocalUsageStatus.EMPTY_WINDOW, usedKb = null), now),
        )
    }

    @Test
    fun r6_unsupported_isKept() {
        val stored = snap(usedKb = 1_000L)
        assertEquals(
            LocalUsageWrite.Kept,
            LocalUsageRules.decide(stored, snap(LocalUsageStatus.UNSUPPORTED, usedKb = null), now),
        )
    }

    @Test
    fun r7_otherMonthStored_revokedReading_keepsOldValue() {
        // 跨月 + 未授权：不删除旧 key（跨月由 displayable 判死，删除会丢诊断信息）
        val stored = snap(usedKb = 1_000L, windowStart = novStart, sampledAt = Instant.parse("2026-11-30T12:00:00+08:00"))
        assertEquals(
            LocalUsageWrite.Kept,
            LocalUsageRules.decide(stored, snap(LocalUsageStatus.NO_USAGE_ACCESS, usedKb = null), now),
        )
    }

    @Test
    fun m6_growingReadingsInSameWindow_areBothRecorded() {
        // M6：同窗口内读数随时间增长 → 后写覆盖前写，不做「同日去重」
        val earlier = snap(usedKb = 1_000L, sampledAt = now.minusSeconds(900))
        val later = snap(usedKb = 5_000L, sampledAt = now)
        assertEquals(LocalUsageWrite.Recorded, LocalUsageRules.decide(earlier, later, now))
    }

    // ---- displayable（R8–R11） ----

    @Test
    fun r8_currentMonthReading_isCurrent() {
        val stored = snap(usedKb = 1_000L, sampledAt = now.minusSeconds(3 * 3600))
        assertEquals(Displayability.Current, LocalUsageRules.displayable(stored, now))
    }

    @Test
    fun r9_lastMonthReading_isOtherMonth() {
        // M11 / M25：上月 OK 值不得当作本月读数
        val stored = snap(usedKb = 1_000L, windowStart = novStart, sampledAt = Instant.parse("2026-11-30T12:00:00+08:00"))
        assertEquals(Displayability.OtherMonth, LocalUsageRules.displayable(stored, now))
    }

    @Test
    fun r10_staleReadingAfterRevocation_isStale() {
        // M3：授权被撤销后旧值保留，但采样太旧 → Stale（读数中断，仍可展示旧值）
        val stored = snap(usedKb = 1_000L, sampledAt = now.minusSeconds(25 * 3600))
        assertEquals(Displayability.Stale, LocalUsageRules.displayable(stored, now))
    }

    @Test
    fun r11_noStoredValue_isNoData() {
        assertEquals(Displayability.NoData, LocalUsageRules.displayable(null, now))
    }

    @Test
    fun currentMonthFutureSampleTime_isStale() {
        // F2：设备时钟跳到未来 → sampledAt 未来化视为不可信，不当作 Current
        val stored = snap(usedKb = 1_000L, sampledAt = now.plusSeconds(25 * 3600))
        assertEquals(Displayability.Stale, LocalUsageRules.displayable(stored, now))
    }
}

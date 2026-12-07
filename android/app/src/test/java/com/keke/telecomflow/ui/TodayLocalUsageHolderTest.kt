package com.keke.telecomflow.ui

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.local.LocalUsageSampler
import com.keke.telecomflow.local.TodayLocalUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * T-b 静默期探针 holder（design §8.6）：四条硬边界逐条断言。
 *
 * - **纯内存零落盘**：结构断言 —— 类的字段里没有任何 `DataStore` / `Preferences`；
 * - **零出网**：结构断言 —— 字段里没有 `TelecomApi`，唯一依赖是 `LocalUsageSampler`；
 * - **时钟注入**：采样器收到的 `now` 必须等于调用方传入值；
 * - **超时 + 节流**：`TODAY_LOCAL_SAMPLE_TIMEOUT` / `TODAY_LOCAL_MIN_REFRESH_MS` 常量 + 行为断言。
 */
class TodayLocalUsageHolderTest {

    private val now: Instant = Instant.parse("2026-12-07T16:05:00Z")
    private val today: LocalDate = now.atZone(CN_ZONE).toLocalDate()
    private val dayStart: Instant = today.atStartOfDay(CN_ZONE).toInstant()

    private fun reading(
        usedKb: Long? = 12_000L,
        status: LocalUsageStatus = LocalUsageStatus.OK,
        complete: Boolean = true,
        sampledAt: Instant = now,
    ): TodayLocalUsage = TodayLocalUsage(
        sampledAt = sampledAt,
        windowStart = dayStart,
        windowEnd = sampledAt,
        usedKb = usedKb,
        coveredFrom = dayStart,
        coverageHours = 1L,
        complete = complete,
        status = status,
    )

    private class FakeSampler(
        var value: TodayLocalUsage,
        var failure: Throwable? = null,
        var delayMs: Long = 0L,
    ) : LocalUsageSampler {
        var todayCalls = 0
        var lastNow: Instant? = null
        var lastEnd: Instant? = null
        var otherCalls = 0

        override suspend fun sample(now: Instant): LocalUsageSnapshot {
            otherCalls += 1
            error("探针不得调用月度采样")
        }

        override suspend fun sampleDaily(now: Instant): Map<LocalDate, Long?> {
            otherCalls += 1
            return emptyMap()
        }

        override suspend fun sampleToday(now: Instant, endExclusive: Instant): TodayLocalUsage {
            todayCalls += 1
            lastNow = now
            lastEnd = endExclusive
            if (delayMs > 0) delay(delayMs)
            failure?.let { throw it }
            return value
        }
    }

    @Test
    fun withinMinRefresh_returnsCached_andDoesNotRequery() = runBlocking {
        val sampler = FakeSampler(reading())
        val holder = TodayLocalUsageHolder(sampler)

        val first = holder.read(now)
        val second = holder.read(now.plusSeconds(30))

        assertEquals(first, second)
        assertEquals("60s 节流窗口内不得再发 binder", 1, sampler.todayCalls)
        assertEquals(0, sampler.otherCalls)
    }

    @Test
    fun afterMinRefresh_resamples() = runBlocking {
        val sampler = FakeSampler(reading())
        val holder = TodayLocalUsageHolder(sampler)

        holder.read(now)
        holder.read(now.plus(Duration.ofMillis(Consts.TODAY_LOCAL_MIN_REFRESH_MS)))

        assertEquals(2, sampler.todayCalls)
    }

    @Test
    fun clockRolledBack_treatedAsStale_andResamples() = runBlocking {
        val sampler = FakeSampler(reading())
        val holder = TodayLocalUsageHolder(sampler)

        holder.read(now)
        holder.read(now.minusSeconds(30))   // 负年龄（时钟回拨 / 漂移）

        assertEquals("负年龄不得复用旧读数", 2, sampler.todayCalls)
    }

    @Test
    fun force_bypassesThrottle() = runBlocking {
        val sampler = FakeSampler(reading())
        val holder = TodayLocalUsageHolder(sampler)

        holder.read(now)
        holder.read(now, force = true)

        assertEquals(2, sampler.todayCalls)
    }

    @Test
    fun nowIsInjected_holderPassesCallerClockToSampler() = runBlocking {
        val sampler = FakeSampler(reading())
        val holder = TodayLocalUsageHolder(sampler)
        val injected = now.plusSeconds(7)

        holder.read(injected)

        assertEquals("holder 不得自读系统时钟：必须用调用方注入的 now", injected, sampler.lastNow)
    }

    @Test
    fun timeout_returnsNull_andCachesNothing() = runBlocking {
        val slow = FakeSampler(reading(), delayMs = 5_000L)
        val holder = TodayLocalUsageHolder(slow, timeout = Duration.ofMillis(40))

        assertNull("探针超时：不出数、不伪造 status", holder.read(now))

        // 超时结果不得被缓存：下一次（仍在节流窗口内）必须重新发起
        slow.delayMs = 0
        val second = holder.read(now.plusSeconds(1))
        assertEquals(reading(), second)
        assertEquals(2, slow.todayCalls)
    }

    @Test
    fun securityExceptionRevokedMidway_doesNotCrash_returnsNull() = runBlocking {
        val sampler = FakeSampler(reading(), failure = SecurityException("revoked"))
        val holder = TodayLocalUsageHolder(sampler)

        assertNull(holder.read(now))
    }

    @Test
    fun cancellation_isNeverSwallowed() {
        // 父协程取消必须上抛（与全项目 N15 同一纪律）
        assertThrows(CancellationException::class.java) {
            runBlocking {
                val sampler = FakeSampler(reading(), failure = CancellationException("cancelled"))
                TodayLocalUsageHolder(sampler).read(now)
            }
        }
    }

    @Test
    fun noUsageAccessReading_passesThroughSoUiCanAskForPermission() = runBlocking {
        // 未授权读数不能被 holder 吞成 null：UI 要按 live.status 提示「去开权限」（NIT-3 的上游）
        val revoked = reading(usedKb = null, status = LocalUsageStatus.NO_USAGE_ACCESS, complete = true)
        val sampler = FakeSampler(revoked)
        val holder = TodayLocalUsageHolder(sampler)

        val value = holder.read(now)

        assertEquals(LocalUsageStatus.NO_USAGE_ACCESS, value?.status)
        assertNull(value?.usedKb)
    }

    @Test
    fun zeroLengthWindowRealZero_isKeptAsZero_notDropped() = runBlocking {
        val zero = reading(usedKb = 0L, status = LocalUsageStatus.EMPTY_WINDOW, complete = true)
        val holder = TodayLocalUsageHolder(FakeSampler(zero))

        assertEquals(0L, holder.read(now)?.usedKb)
    }

    @Test
    fun structural_noStoreNoApi_soItCannotWriteOrGoOnline() {
        // 「纯内存零落盘 + 零出网」的结构断言：字段类型里不得出现 DataStore / Preferences / TelecomApi
        val fieldTypes = TodayLocalUsageHolder::class.java.declaredFields.map { it.type.name }
        assertTrue(
            "holder 不得持有任何落盘依赖：$fieldTypes",
            fieldTypes.none { it.contains("DataStore") || it.contains("Preferences") },
        )
        assertTrue(
            "holder 不得持有出网依赖：$fieldTypes",
            fieldTypes.none { it.contains("TelecomApi") || it.contains("OkHttp") },
        )
        assertTrue(
            "唯一数据来源必须是本机采样器：$fieldTypes",
            fieldTypes.any { it == LocalUsageSampler::class.java.name },
        )
    }

    @Test
    fun timeoutAndThrottleUseTheSharedConstants() {
        assertEquals(60_000L, Consts.TODAY_LOCAL_MIN_REFRESH_MS)
        assertEquals(Duration.ofSeconds(5), Consts.TODAY_LOCAL_SAMPLE_TIMEOUT)
    }

    // ---- NIT-4：取消不挂锁 / 失败读数不缓存 / stale 读数必被覆盖 ----

    @Test
    fun cancellationMidQuery_releasesMutex_nextReadSucceeds() = runBlocking {
        // 查询中途取消：异常上抛，但 Mutex 必须已释放，下一次 read 能正常拿到值
        val sampler = FakeSampler(reading(), failure = CancellationException("cancel mid-query"))
        val holder = TodayLocalUsageHolder(sampler)
        var thrown: CancellationException? = null
        try {
            holder.read(now)
        } catch (error: CancellationException) {
            thrown = error
        }
        assertTrue("取消必须上抛", thrown != null)

        sampler.failure = null
        val value = holder.read(now)
        assertEquals("取消后锁必须已释放，下一次 read 应成功", reading(), value)
        assertEquals(2, sampler.todayCalls)
    }

    @Test
    fun errorReading_isReturnedButNotCached_soNextTickRetries() = runBlocking {
        // 真实采样器把 nsm 超时/失败映射成 ERROR 读数（usedKb = null），它不抛异常：
        // holder 原样返回（UI 能显示「读取失败」），但不缓存 → 下个 tick 重试
        val errorReading = reading(usedKb = null, status = LocalUsageStatus.ERROR)
        val sampler = FakeSampler(errorReading)
        val holder = TodayLocalUsageHolder(sampler)

        val first = holder.read(now)
        assertEquals(LocalUsageStatus.ERROR, first?.status)
        assertNull(first?.usedKb)

        // 仍在 60s 节流窗口内，但失败读数不得被缓存 → 立刻重试
        sampler.value = reading(usedKb = 555L)
        val second = holder.read(now.plusSeconds(5))

        assertEquals(555L, second?.usedKb)
        assertEquals("失败读数不得进缓存", 2, sampler.todayCalls)
    }

    @Test
    fun staleNoAccessReading_isReplacedByFreshOkReading() = runBlocking {
        // Stage 2 NIT-3 的回归：早间 NO_USAGE_ACCESS 缓存不得盖住之后授权的新读数
        val revoked = reading(usedKb = null, status = LocalUsageStatus.NO_USAGE_ACCESS, complete = false)
        val sampler = FakeSampler(revoked)
        val holder = TodayLocalUsageHolder(sampler)

        assertEquals(LocalUsageStatus.NO_USAGE_ACCESS, holder.read(now)?.status)

        // 用户去开了权限：过了节流窗口后必须拿到新的 OK 读数（且 complete=true 才可用）
        sampler.value = reading(usedKb = 1_242_731L, status = LocalUsageStatus.OK)
        val fresh = holder.read(now.plus(Duration.ofMillis(Consts.TODAY_LOCAL_MIN_REFRESH_MS)))

        assertEquals(LocalUsageStatus.OK, fresh?.status)
        assertEquals(1_242_731L, fresh?.usedKb)
        assertTrue(fresh?.complete == true)
        assertEquals(2, sampler.todayCalls)
    }

    @Test
    fun completeFalseReading_isStillCached_butCallersMustRejectIt() = runBlocking {
        // 读数本身（含 complete=false）会被缓存以免每次重绘都打 binder；
        // 「能不能用」由 TodayUsageRules 判定（complete=false ⇒ 降级），holder 不替它做决定
        val partial = reading(usedKb = 9_000L, complete = false)
        val sampler = FakeSampler(partial)
        val holder = TodayLocalUsageHolder(sampler)

        holder.read(now)
        val second = holder.read(now.plusSeconds(10))

        assertEquals(partial, second)
        assertEquals("窗口不完整的读数仍算一次有效采样", 1, sampler.todayCalls)
    }
}

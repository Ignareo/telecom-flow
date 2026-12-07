package com.keke.telecomflow.local

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.data.serial.InstantIso8601Serializer
import com.keke.telecomflow.data.serial.NullableInstantSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * 当天本机读数：`[今天 00:00, endExclusive)`（PLAN §9 T-b 探针 / §8.1 补量段共用）。
 *
 * - `usedKb == null` ⇒ 不可得（未授权 / 不支持 / 读失败 / 跨开机点），**禁止 0 兜底**；
 * - `complete = windowStart >= bootAt`：`false` 表示窗口跨开机点，读数偏低，不出数（与 R3 同源）；
 * - **不落盘**：静默期探针只存在内存 holder 里，补量段由 `TodayLocalGap` 单独落键。
 */
@Serializable
data class TodayLocalUsage(
    @Serializable(with = InstantIso8601Serializer::class) val sampledAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class) val windowStart: Instant,
    @Serializable(with = InstantIso8601Serializer::class) val windowEnd: Instant,
    val usedKb: Long?,
    @Serializable(with = NullableInstantSerializer::class) val coveredFrom: Instant?,
    val coverageHours: Long,
    val complete: Boolean,
    val status: LocalUsageStatus,
    val schemaVersion: Int = 1,
)

/**
 * 本机用量采样出口。**永不抛异常**：所有失败都映射成 [LocalUsageStatus]，
 * `now` 由调用方（`RefreshCoordinator` 的 `AppClock`）注入，实现内不直读系统时钟。
 */
interface LocalUsageSampler {
    suspend fun sample(now: Instant): LocalUsageSnapshot

    /**
     * 逐日本机用量（KB）：`null` = 当日无覆盖（早于/跨开机点）或该日读取失败。
     * 失败时返回空 map（调用方保留旧历史、UI 回退账单源），**永不抛**。
     */
    suspend fun sampleDaily(now: Instant): Map<LocalDate, Long?> = emptyMap()

    /**
     * 当天窗口采样：`[今天 00:00, endExclusive)`。
     *
     * 与 [sample] **共用同一套降级阶梯**（见 `NsmLocalUsageSampler.readWindow`），只是窗口更短、
     * 超时用 `TODAY_LOCAL_SAMPLE_TIMEOUT`。`endExclusive == 今天 00:00` ⇒ 直接返回
     * `EMPTY_WINDOW / 0 / complete = true`，**不发 binder**（`CancellationException` 仍上抛）。
     */
    suspend fun sampleToday(now: Instant, endExclusive: Instant = now): TodayLocalUsage
}

/**
 * 唯一实现：`NetworkStatsManager`（进程内 binder 调用，**零出网**、零 shell、零 root）。
 *
 * 口径（PLAN §9 / design §1）：
 * - `querySummaryForDevice(TYPE_MOBILE, subscriberId = null, windowStart, windowEnd)`：
 *   `subscriberId = null` 是官方允许路径，语义 = 「所有移动网络合并」（双卡不可拆，禁止宣称单卡）；
 * - `usedKb = (rx + tx) / 1024`（上下行合并，与电信账单口径一致）；
 * - `queryDetails` 只取最早 `startTimeStamp` 作为 `coveredFrom`，**不落任何桶明细**；
 * - 整段 `Dispatchers.IO` + `withTimeout(...)`，超时按 `ERROR`。
 *
 * 降级顺序（唯一实现 [readWindow]，`sample` / `sampleToday` 都走它；唯一闸门在 [UsageAccess]，探测不写状态）：
 * 0 长度窗口 → 不发 binder 直接 `EMPTY_WINDOW / 0` → 无 appops → 不调 nsm（`NO_USAGE_ACCESS`）
 * → 调 nsm 抛 `SecurityException` → `NO_USAGE_ACCESS` → 服务缺失 / `UnsupportedOperationException`
 * → `UNSUPPORTED` → 超时 / 其余异常 → `ERROR`。
 */
class NsmLocalUsageSampler(
    context: Context,
    @Suppress("unused") private val clock: AppClock,
) : LocalUsageSampler {

    private val appContext: Context = context.applicationContext

    override suspend fun sample(now: Instant): LocalUsageSnapshot {
        val window = LocalUsageWindow.windowOf(now)
        val bootAt = bootAt(now)
        val reading = readWindow(window, bootAt, Consts.LOCAL_USAGE_SAMPLE_TIMEOUT)
        return snapshot(now, window, bootAt, reading)
    }

    override suspend fun sampleToday(now: Instant, endExclusive: Instant): TodayLocalUsage {
        val window = LocalUsageWindow.dayWindow(now, endExclusive)
        val bootAt = bootAt(now)
        val reading = readWindow(window, bootAt, Consts.TODAY_LOCAL_SAMPLE_TIMEOUT)
        return todayUsage(now, window, bootAt, reading)
    }

    /**
     * 逐日采样（PLAN §9 折线图）：**一天一次** `querySummaryForDevice(dayStart, nextDayStart)`，
     * 不解析 `queryDetails` 的桶求和 —— 同一次 dump 里 3600s / 7200s 两种桶并存，
     * 按桶逐条相加会重复计数（系统页 12-01 出现 2× 的元凶）。
     *
     * 覆盖判定与聚合交给纯函数 [LocalDailyUsage]；本方法只负责「按天取数 + 异常降级」。
     */
    override suspend fun sampleDaily(now: Instant): Map<LocalDate, Long?> {
        if (!UsageAccess.hasAccess(appContext)) return emptyMap()
        val bootAt = bootAt(now)
        return try {
            withContext(Dispatchers.IO) {
                withTimeout(Consts.LOCAL_DAILY_SAMPLE_TIMEOUT.toMillis()) {
                    val manager = appContext.getSystemService(NetworkStatsManager::class.java)
                        ?: return@withTimeout emptyMap()
                    val bucketsByDay = LocalDailyUsage.daysOf(now).associateWith { day ->
                        sampleDay(manager, day, bootAt, now)
                    }
                    LocalDailyUsage.aggregate(bucketsByDay, bootAt, now)
                }
            }
        } catch (error: TimeoutCancellationException) {
            Log.w(TAG, "逐日采样超时，保留既有历史")
            emptyMap()
        } catch (error: CancellationException) {
            throw error   // 父协程取消，不吞
        } catch (error: SecurityException) {
            Log.w(TAG, "逐日采样被撤销授权，回退账单源")
            emptyMap()
        } catch (error: UnsupportedOperationException) {
            Log.w(TAG, "逐日采样不支持")
            emptyMap()
        } catch (error: Exception) {
            Log.w(TAG, "逐日采样失败：${error.message}")
            emptyMap()
        }
    }

    /** 单日窗口（`[dayStart, nextDayStart)`）的一次 summary 查询；早于开机直接返回 null（不发调用）。 */
    private fun sampleDay(
        manager: NetworkStatsManager,
        day: LocalDate,
        bootAt: Instant,
        now: Instant,
    ): Long? {
        val dayStart = day.atStartOfDay(CN_ZONE).toInstant()
        if (dayStart.isAfter(now)) return null          // 未来日（防御）：不查
        if (dayStart.isBefore(bootAt)) return null      // R3：跨开机点 / 早于开机不产值
        val dayEnd = day.plusDays(1).atStartOfDay(CN_ZONE).toInstant()
        val bucket = manager.querySummaryForDevice(
            Consts.NETWORK_TYPE_MOBILE_CELLULAR,
            null,
            dayStart.toEpochMilli(),
            dayEnd.toEpochMilli(),
        )
        val totalBytes = (bucket?.rxBytes ?: 0L) + (bucket?.txBytes ?: 0L)
        return totalBytes / 1024L
    }

    /**
     * 降级阶梯的**唯一实现**：`sample()` 与 `sampleToday()` 共用，禁止复制第二份。
     *
     * 0 长度窗口（`end == start`）是「真 0」：不发 binder，直接 `EMPTY_WINDOW / 0`。
     */
    private suspend fun readWindow(
        window: LocalUsageWindow.Window,
        bootAt: Instant,
        timeout: Duration,
    ): Reading {
        if (!window.end.isAfter(window.start)) {
            return Reading(usedKb = 0L, coveredFrom = window.start, status = LocalUsageStatus.EMPTY_WINDOW)
        }
        if (!UsageAccess.hasAccess(appContext)) {
            return Reading(usedKb = null, coveredFrom = null, status = LocalUsageStatus.NO_USAGE_ACCESS)
        }
        return try {
            withContext(Dispatchers.IO) {
                withTimeout(timeout.toMillis()) {
                    queryWindow(window, bootAt)
                }
            }
        } catch (error: TimeoutCancellationException) {
            Reading(null, null, LocalUsageStatus.ERROR)
        } catch (error: CancellationException) {
            throw error   // 父协程取消，不吞
        } catch (error: SecurityException) {
            // 授权在执行中被撤销的竞态（L9）：降级为未授权，不当作 ERROR
            Reading(null, null, LocalUsageStatus.NO_USAGE_ACCESS)
        } catch (error: UnsupportedOperationException) {
            Reading(null, null, LocalUsageStatus.UNSUPPORTED)
        } catch (error: Exception) {
            Reading(null, null, LocalUsageStatus.ERROR)
        }
    }

    /** 一次 summary 查询 + 空桶判定（不含异常降级，异常由 [readWindow] 统一收口）。 */
    private fun queryWindow(window: LocalUsageWindow.Window, bootAt: Instant): Reading {
        val manager = appContext.getSystemService(NetworkStatsManager::class.java)
            ?: return Reading(null, null, LocalUsageStatus.UNSUPPORTED)

        val bucket = manager.querySummaryForDevice(
            Consts.NETWORK_TYPE_MOBILE_CELLULAR,
            null,
            window.start.toEpochMilli(),
            window.end.toEpochMilli(),
        )
        val totalBytes = (bucket?.rxBytes ?: 0L) + (bucket?.txBytes ?: 0L)
        // 覆盖起点：nsm 最早桶；没有桶时用「开机时刻 / 窗口起点」中较晚者（重启前不可读）
        val coveredFrom = earliestBucketStart(manager, window) ?: coverageFallbackStart(window.start, bootAt)

        if (totalBytes <= 0L) {
            // 空桶：只有窗口被开机完整覆盖才是「真 0」，否则 null（不拿 0 冒充）
            val usedKb = if (window.start >= bootAt) 0L else null
            return Reading(usedKb, coveredFrom, LocalUsageStatus.EMPTY_WINDOW)
        }
        // 不足 1KB 的边角不为 0：`usedKb == 0` 只允许出现在「窗口被开机完整覆盖」的空桶场景
        val usedKb = if (totalBytes < 1024L) 1L else totalBytes / 1024L
        return Reading(usedKb, coveredFrom, LocalUsageStatus.OK)
    }

    /** 最早桶起点：只读时间戳，不保留任何 bucket 明细（S8）。 */
    private fun earliestBucketStart(manager: NetworkStatsManager, window: LocalUsageWindow.Window): Instant? {
        val stats = try {
            manager.queryDetails(
                Consts.NETWORK_TYPE_MOBILE_CELLULAR,
                null,
                window.start.toEpochMilli(),
                window.end.toEpochMilli(),
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            return null
        }
        return stats.use { details ->
            var earliest: Long? = null
            while (details.hasNextBucket()) {
                val bucket = NetworkStats.Bucket()
                details.getNextBucket(bucket)
                val bucketStart = bucket.startTimeStamp
                if (earliest == null || bucketStart < earliest) earliest = bucketStart
            }
            earliest?.let(Instant::ofEpochMilli)
        }
    }

    /** 设备开机时刻：`now − elapsedRealtime()`（不依赖系统时钟直读，也避开 wall clock 调整）。 */
    private fun bootAt(now: Instant): Instant = now.minusMillis(SystemClock.elapsedRealtime())

    private fun coverageFallbackStart(windowStart: Instant, bootAt: Instant): Instant =
        if (windowStart.isAfter(bootAt) || windowStart == bootAt) windowStart else bootAt

    private companion object {
        const val TAG = "LocalUsageSampler"
    }

    /** 一次窗口查询的读数（不含窗口元数据）：两个出口各取所需字段，阶梯只有一份。 */
    private data class Reading(
        val usedKb: Long?,
        val coveredFrom: Instant?,
        val status: LocalUsageStatus,
    )

    private fun snapshot(
        now: Instant,
        window: LocalUsageWindow.Window,
        bootAt: Instant,
        reading: Reading,
    ): LocalUsageSnapshot {
        val coverage = LocalUsageWindow.coverage(window.start, reading.coveredFrom, bootAt, now)
        return LocalUsageSnapshot(
            sampledAt = now,
            windowStart = window.start,
            windowEnd = window.end,
            usedKb = reading.usedKb,
            coveredFrom = reading.coveredFrom,
            coverageHours = coverage.coverageHours,
            status = reading.status,
        )
    }

    private fun todayUsage(
        now: Instant,
        window: LocalUsageWindow.Window,
        bootAt: Instant,
        reading: Reading,
    ): TodayLocalUsage {
        val coverage = LocalUsageWindow.coverage(window.start, reading.coveredFrom, bootAt, now)
        return TodayLocalUsage(
            sampledAt = now,
            windowStart = window.start,
            windowEnd = window.end,
            usedKb = reading.usedKb,
            coveredFrom = reading.coveredFrom,
            coverageHours = coverage.coverageHours,
            // 与 `LocalDailyUsage.aggregate` 的 R3 同源：窗口起点早于开机点 ⇒ 读数偏低，不出数
            complete = window.start >= bootAt,
            status = reading.status,
        )
    }
}

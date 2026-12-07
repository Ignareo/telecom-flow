package com.keke.telecomflow.ui

import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.local.LocalUsageSampler
import com.keke.telecomflow.local.TodayLocalUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.time.Instant

/**
 * T-b 静默期读数：**纯内存、零落盘、零出网**的本机读数缓存（design §8.6）。
 *
 * 四条硬边界：
 * 1. **纯内存**：只持有 `Entry`，不依赖任何 `DataStore`（构造参数即证据）→ 不可能违反「Skip 零写」；
 * 2. **零出网**：唯一依赖是 `LocalUsageSampler`（`NetworkStatsManager`），不碰 `TelecomApi`；
 * 3. **时钟注入**：`now` 全部由调用方（`graph.clock`）传入，本类不读系统时钟；
 * 4. **超时 + 节流**：`withTimeout(TODAY_LOCAL_SAMPLE_TIMEOUT)` + 最小刷新间隔 `TODAY_LOCAL_MIN_REFRESH_MS`
 *    （首页 30s 重绘 tick 不会变成 30s 一次 binder）。
 *
 * 探针失败（超时 / 采样器抛 `SecurityException` 等）一律返回 `null` 且不缓存：不伪造读数、不用 0 顶，
 * UI 侧落到 `LOCAL_ABSENT`（「—」）。**禁止**吞掉父协程取消（`CancellationException` 上抛）。
 *
 * 两条失败路径的**语义差别**（NIT-4，故意保留并在此写明）：
 * - 真实采样器 `sampleToday()` 自己把「nsm 超时 / 读失败」映射成 **`ERROR` 状态 + `usedKb = null` 的读数**，
 *   它**不会抛异常**。holder 会把这个读数**原样返回**（UI 能显示「读取失败」文案），但**不缓存**
 *   （`usedKb == null` 不入缓存），于是下一个 tick（30 s 后）会重试；
 * - holder 自己的 `withTimeout` 只在采样器「卡死超过超时」这种极端情况触发（正常实现不可达），
 *   此时返回 `null`（无读数、不缓存），同样下个 tick 重试。
 * 两条路径的**共性**是「失败不缓存、下轮重试」；差异只在「有没有可展示的状态」。测试对两条分别断言。
 */
class TodayLocalUsageHolder(
    private val sampler: LocalUsageSampler,
    private val minRefresh: Duration = Duration.ofMillis(Consts.TODAY_LOCAL_MIN_REFRESH_MS),
    private val timeout: Duration = Consts.TODAY_LOCAL_SAMPLE_TIMEOUT,
) {

    private data class Entry(val value: TodayLocalUsage, val sampledAt: Instant)

    private val mutex = Mutex()
    private var entry: Entry? = null

    /** 命中节流窗口直接返回缓存；`force` 用于首次挂载 / 手动刷新后。 */
    suspend fun read(now: Instant, force: Boolean = false): TodayLocalUsage? = mutex.withLock {
        val cached = entry
        if (!force && cached != null && isFresh(cached, now)) return@withLock cached.value
        val value = try {
            withTimeout(timeout.toMillis()) { sampler.sampleToday(now) }
        } catch (error: TimeoutCancellationException) {
            // 探针超时：本次无读数（采样器内部同源同名超时通常先触发，这里是兜底）
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 采样器契约是「不抛」，这里只兜极端情况（例如授权在执行中被撤销）：不崩、不出数
            null
        }
        if (value != null && value.usedKb != null) entry = Entry(value, now)
        value
    }

    /**
     * 新鲜度：`now − sampledAt ∈ [0, minRefresh)`。
     * 负值（时钟回拨 / 漂移）视为过期立即重采，不外推旧读数。
     */
    private fun isFresh(cached: Entry, now: Instant): Boolean {
        val age = Duration.between(cached.sampledAt, now)
        return !age.isNegative && age < minRefresh
    }
}

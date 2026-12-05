package com.keke.telecomflow.data.model

import com.keke.telecomflow.data.serial.InstantIso8601Serializer
import com.keke.telecomflow.data.serial.NullableInstantSerializer
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * 本机用量采样状态（PLAN §8「本机已用」；全部 5 个格子都要有落点，禁止只实现 OK）。
 *
 * | status | 触发 | usedKb | 落盘 | UI |
 * |---|---|---|---|---|
 * | `OK` | nsm 正常返回且覆盖可判定 | 数值（可为 0，仅窗口被开机完整覆盖时） | 写 | 出数 |
 * | `NO_USAGE_ACCESS` | appops 未授予 / 查询中 `SecurityException` | `null` | 不写（Kept） | 引导 Banner + 保留旧值 |
 * | `EMPTY_WINDOW` | nsm 返回空桶 | `0`（窗口被开机完整覆盖）否则 `null` | 仅 `usedKb != null` 时写 | `0 GB` 或 `—` |
 * | `UNSUPPORTED` | `getSystemService` 为 null / `UnsupportedOperationException` | `null` | 不写 | 「本机不支持」 |
 * | `ERROR` | 超时 / 其他异常 | `null` | 不写 | 「读取失败」+ 保留旧值 |
 */
enum class LocalUsageStatus { OK, NO_USAGE_ACCESS, EMPTY_WINDOW, UNSUPPORTED, ERROR }

/**
 * 一次本机用量采样（落 `dailyDataStore` 的 `local_usage_v1` 键，单 JSON 值）。
 *
 * 口径（PLAN §9）：双卡合并的上行+下行合计；`usedKb == null` ⇔ 读不到/不可信，
 * **禁止**用 0 兜底；`windowStart` 固定为 `Asia/Shanghai` 自然月起点。
 */
@Serializable
data class LocalUsageSnapshot(
    @Serializable(with = InstantIso8601Serializer::class) val sampledAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class) val windowStart: Instant,
    @Serializable(with = InstantIso8601Serializer::class) val windowEnd: Instant,
    /** rx+tx 合并（KB）。null = 读不到/不可信；0 只在「窗口被开机完整覆盖」时出现。 */
    val usedKb: Long?,
    /** 最早可用桶起点（覆盖度用）；null = 无桶。 */
    @Serializable(with = NullableInstantSerializer::class) val coveredFrom: Instant?,
    val coverageHours: Long,
    val status: LocalUsageStatus,
    val schemaVersion: Int = 1,
)

package com.keke.telecomflow.local

import android.util.Log
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.model.LocalUsageStatus
import com.keke.telecomflow.data.serial.InstantIso8601Serializer
import com.keke.telecomflow.data.serial.LocalDateYmdSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private const val TAG = "TodayLocalGap"

/**
 * 当天首条快照之前的本机补量段：`[今天 00:00, f.at)`（键 `local_today_gap_v1`）。
 *
 * 只落**完整可读**的值：`usedKb == null` / `complete == false` 一律零写（不落偏低的数）。
 * `usedKb` 非空 ⇒ 编译期即保证 `null != 0` 纪律（不可得的段在 `AppGraph` 侧就不构造本类型）。
 */
@Serializable
data class TodayLocalGap(
    @Serializable(with = LocalDateYmdSerializer::class) val date: LocalDate,
    @Serializable(with = InstantIso8601Serializer::class) val gapStart: Instant,
    @Serializable(with = InstantIso8601Serializer::class) val gapEnd: Instant,
    val usedKb: Long,
    val status: LocalUsageStatus,
    @Serializable(with = InstantIso8601Serializer::class) val sampledAt: Instant,
    val schemaVersion: Int = 1,
)

/** 补量段的落盘 / 匹配判据（唯一实现；复用既有 `LocalUsageWrite`，不新增枚举）。 */
object TodayLocalGapRules {

    /** 采样窗口：`[今天 00:00, endExclusive)`；`endExclusive == dayStart` 时是 0 长度窗口。 */
    fun windowOf(date: LocalDate, endExclusive: Instant, zone: ZoneId = CN_ZONE): LocalUsageWindow.Window =
        LocalUsageWindow.Window(date.atStartOfDay(zone).toInstant(), endExclusive)

    /**
     * 存值能否用于本日首条快照的补量（`compose` 的唯一入口）。
     *
     * 毫秒截断比较：落盘序列化会截到毫秒，直接用 `Instant` 等值会因纳秒被截而永远不匹配。
     * `gapEnd` 必须在 `f.at` 之前或相等（**不重叠**账单段），尾部空隙不超过 `TODAY_GAP_TAIL_TOLERANCE`。
     */
    fun matchesDay(first: DailySnapshot, gap: TodayLocalGap, zone: ZoneId = CN_ZONE): Boolean {
        if (gap.date != first.date) return false
        val dayStart = first.date.atStartOfDay(zone).toInstant()
        if (gap.gapStart != dayStart) return false
        if (gap.gapEnd.isBefore(gap.gapStart)) return false
        val end = first.at.truncateToMillis()
        if (gap.gapEnd.isAfter(end)) return false
        return Duration.between(gap.gapEnd, end) <= Consts.TODAY_GAP_TAIL_TOLERANCE
    }

    /** `Recorded` = 需要写；`Kept` = **该键零写**（同日同端点已落 / 读数不可信）。 */
    fun decide(stored: TodayLocalGap?, incoming: TodayLocalGap): LocalUsageWrite {
        if (incoming.status != LocalUsageStatus.OK && incoming.status != LocalUsageStatus.EMPTY_WINDOW) {
            return LocalUsageWrite.Kept
        }
        if (incoming.gapEnd.isBefore(incoming.gapStart)) return LocalUsageWrite.Kept
        val same = stored != null &&
            stored.date == incoming.date &&
            !stored.gapEnd.isBefore(incoming.gapEnd)
        return if (same) LocalUsageWrite.Kept else LocalUsageWrite.Recorded
    }
}

/**
 * 写序④ 的补量段落盘（唯一实现）：只在「本日首条快照已存在」时采一次 `[00:00, f.at)`。
 *
 * 四种零写 / 零 binder 拦截（N18）：
 * ① 当天无首条快照（`D13`）/ 首条快照在未来（`D14`）→ 不采样；
 * ② `stored` 已是同日同端点（`D10`）→ 不采样、不写；
 * ③ 读数不可信（`usedKb == null` / `!complete`，`D3`–`D9`）→ 不写；
 * ④ 采到的状态不可信（`ERROR` / `UNSUPPORTED` / `NO_USAGE_ACCESS`）→ 由 `decide` 判 `Kept`。
 *
 * **异常边界与 `RefreshCoordinator.recordLocalUsageQuietly` 同构**：`CancellationException` 先上抛，
 * 其余只记日志——**禁止**用 `runCatching`（会吞取消，违反 N15）。
 *
 * @return 实际落盘（`Recorded`）的补量段；零写返回 `null`
 */
suspend fun recordTodayGapQuietly(
    now: Instant,
    readSnapshots: suspend () -> List<DailySnapshot>,
    readStored: suspend () -> TodayLocalGap?,
    sampleToday: suspend (endExclusive: Instant) -> TodayLocalUsage,
    record: suspend (TodayLocalGap) -> LocalUsageWrite,
    zone: ZoneId = CN_ZONE,
): TodayLocalGap? {
    return try {
        // 读也必须在异常边界内：DataStore 读失败同样只记日志，不改 RunReport
        val snapshots = readSnapshots()
        val stored = readStored()
        recordTodayGap(now, snapshots, stored, sampleToday, record, zone)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, "补量段采样失败：${error.message}")
        null
    }
}

internal suspend fun recordTodayGap(
    now: Instant,
    snapshots: List<DailySnapshot>,
    stored: TodayLocalGap?,
    sampleToday: suspend (endExclusive: Instant) -> TodayLocalUsage,
    record: suspend (TodayLocalGap) -> LocalUsageWrite,
    zone: ZoneId = CN_ZONE,
): TodayLocalGap? {
    val today = now.atZone(zone).toLocalDate()
    val first = snapshots.firstOrNull { it.date == today } ?: return null      // D13：无当天快照
    val firstAt = first.at.truncateToMillis()
    if (firstAt.isAfter(now)) return null                                      // D14：未来快照
    if (stored != null && stored.date == today && !stored.gapEnd.isBefore(firstAt)) {
        return null                                                           // D10：同日同端点，零写零 binder
    }
    val window = TodayLocalGapRules.windowOf(today, firstAt, zone)
    val sample = sampleToday(window.end)
    if (!sample.complete || sample.usedKb == null) return null                  // D3–D9：不落偏低的数
    val incoming = TodayLocalGap(
        date = today,
        gapStart = window.start,
        gapEnd = window.end,
        usedKb = sample.usedKb,
        status = sample.status,
        sampledAt = now,
    )
    return if (record(incoming) == LocalUsageWrite.Recorded) incoming else null
}

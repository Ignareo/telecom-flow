package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs

enum class ResetReason { CROSS_MONTH, PLAN_CHANGED }

sealed interface SnapshotUpdate {
    /** 当天已有快照 → 原样保留（first-of-day 不可变）。 */
    data object Unchanged : SnapshotUpdate

    data class Appended(val snapshots: List<DailySnapshot>) : SnapshotUpdate

    data class Reset(val snapshots: List<DailySnapshot>, val reason: ResetReason) : SnapshotUpdate
}

/** 快照规则的纯函数口径，单测直接打这里（§9.1 的 SnapshotStoreTest）。 */
object SnapshotRules {

    fun update(buffer: List<DailySnapshot>, incoming: DailySnapshot): SnapshotUpdate {
        val last = buffer.lastOrNull()
        // 1) 同日不可变 + 日期回拨（时钟/时区异常）都按「不顺时间轴」处理：保持缓冲原样
        if (last != null && !incoming.date.isAfter(last.date)) return SnapshotUpdate.Unchanged
        // 2) 跨月（自然月）→ 清空缓冲
        if (last != null && YearMonth.from(last.date) != YearMonth.from(incoming.date)) {
            return SnapshotUpdate.Reset(listOf(incoming), ResetReason.CROSS_MONTH)
        }
        // 3) 套餐变更 → 清空缓冲，当天不出「连续消耗」提示
        if (last != null && planChanged(last, incoming)) {
            return SnapshotUpdate.Reset(listOf(incoming), ResetReason.PLAN_CHANGED)
        }
        // 4) 追加并裁剪到 31 条（按 date 升序丢最旧）
        return SnapshotUpdate.Appended((buffer + incoming).takeLast(Consts.SNAPSHOT_LIMIT))
    }

    /**
     * 套餐变更判定（P1 口径）：
     * ① `commonBalanceKb` 上升 > 1024 KB 且 `commonUsedKb` 未下降；或
     * ② 派生总量变化 > 5%（`previousTotal <= 0` 时跳过百分比判断，不除零）。
     */
    fun planChanged(previous: DailySnapshot, current: DailySnapshot): Boolean {
        val balanceJump = current.commonBalanceKb - previous.commonBalanceKb > Consts.PLAN_CHANGE_BALANCE_KB
        val usedNotDown = current.commonUsedKb >= previous.commonUsedKb
        if (balanceJump && usedNotDown) return true
        val previousTotal = previous.commonUsedKb + previous.commonBalanceKb
        if (previousTotal <= 0L) return false                       // 守卫：不除零
        val currentTotal = current.commonUsedKb + current.commonBalanceKb
        val ratio = abs(currentTotal - previousTotal).toDouble() / previousTotal.toDouble()
        return ratio > Consts.PLAN_CHANGE_RATIO
    }

    /**
     * 今日已用（KB）：`当前月累计 - 当天首条快照的月累计`。
     *
     * 电信接口只给 `commonUsedKb`（月累计），没有 today 字段；当天快照是 first-of-day 不可变，
     * 因此它与当前值的差就是「自当天首次采样以来」的增量，界面必须标注该口径。
     * 无当天快照 / 当前值缺失 / 差值为负（跨套餐重置）→ null，界面显示「—」，禁止 0 兜底。
     */
    fun todayUsedKb(
        snapshots: List<DailySnapshot>,
        currentUsedKb: Long?,
        today: LocalDate,
    ): Long? {
        if (currentUsedKb == null) return null
        val baseline = snapshots.firstOrNull { it.date == today }?.commonUsedKb ?: return null
        val delta = currentUsedKb - baseline
        return if (delta >= 0L) delta else null
    }

    /**
     * 近 N 日每日用量（KB，相邻快照差）：供过去几日折线图使用，不做归一化。
     * 只保留日期连续且差值为正的日差；缺任一条件该点不产出（图上缺口，不填 0）。
     */
    fun dailyUsageKb(snapshots: List<DailySnapshot>, days: Int): List<DailyUsage> {
        if (snapshots.size < 2 || days <= 1) return emptyList()
        val window = snapshots.takeLast(days + 1)
        val result = mutableListOf<DailyUsage>()
        for (index in 1 until window.size) {
            val previous = window[index - 1]
            val current = window[index]
            if (ChronoUnit.DAYS.between(previous.date, current.date) != 1L) continue
            val delta = current.commonUsedKb - previous.commonUsedKb
            if (delta > 0L) result += DailyUsage(current.date, delta)
        }
        return result
    }

    /** 近 N 日日均用量（KB）：取 [dailyUsageKb] 的点位均值，不足 1 点返回 null（UI 显示「—」）。 */
    fun dailyAverageKb(snapshots: List<DailySnapshot>, days: Int): Long? {
        val points = dailyUsageKb(snapshots, days)
        if (points.isEmpty()) return null
        return (points.sumOf { it.usedKb } / points.size.toLong())
    }

    /** 趋势判定：需要 4 条快照 = 3 个连续有效日差，且 3 天都 > 1.5 × 判定时刻的日均可用。 */
    fun trendWarning(snapshots: List<DailySnapshot>, dailyAllowanceKb: Double?): TrendView {
        if (snapshots.size < Consts.TREND_REQUIRED_SNAPSHOTS) {
            return TrendView(TrendLevel.INSUFFICIENT, emptyList())
        }
        val window = snapshots.takeLast(Consts.TREND_REQUIRED_SNAPSHOTS)
        val days = mutableListOf<TrendDay>()
        for (index in 1 until window.size) {
            val previous = window[index - 1]
            val current = window[index]
            if (ChronoUnit.DAYS.between(previous.date, current.date) != 1L) {
                return TrendView(TrendLevel.INSUFFICIENT, emptyList())
            }
            val elapsed = Duration.between(previous.at, current.at)
            if (elapsed < Consts.SNAPSHOT_MIN_GAP || elapsed > Consts.SNAPSHOT_MAX_GAP) {
                return TrendView(TrendLevel.INSUFFICIENT, emptyList())
            }
            val deltaKb = current.commonUsedKb - previous.commonUsedKb
            if (deltaKb <= 0L) return TrendView(TrendLevel.INSUFFICIENT, emptyList())
            // 按采样间隔归一化到 24h
            val perDay = deltaKb.toDouble() * Consts.SECONDS_PER_DAY / elapsed.seconds.toDouble()
            days += TrendDay(current.date, perDay)
        }
        val allowance = dailyAllowanceKb ?: return TrendView(TrendLevel.UNKNOWN, days)
        val threshold = allowance * Consts.TREND_FACTOR
        val level = if (days.all { it.usedKbPerDay > threshold }) TrendLevel.HIGH else TrendLevel.NORMAL
        return TrendView(level, days)
    }
}

enum class TrendLevel { HIGH, NORMAL, UNKNOWN, INSUFFICIENT }

data class TrendDay(val date: LocalDate, val usedKbPerDay: Double)

/** 折线图的一个日用量点：date 是采样日，usedKb 是与前一日快照的差（不是归一化速率）。 */
data class DailyUsage(val date: LocalDate, val usedKb: Long)

data class TrendView(val level: TrendLevel, val days: List<TrendDay>)

/** 落盘：单 JSON 值，31 条上限，写入前全部过 [SnapshotRules]。 */
class SnapshotStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val serializer = ListSerializer(DailySnapshot.serializer())

    /** UI 只读流（趋势提示），不参与写入判定。 */
    val snapshots: Flow<List<DailySnapshot>> = dataStore.data.map { prefs ->
        prefs[KEY_SNAPSHOTS]?.let { raw ->
            runCatching { AppJson.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    suspend fun read(): List<DailySnapshot> = withContext(io) {
        val raw = dataStore.data.first()[KEY_SNAPSHOTS] ?: return@withContext emptyList()
        runCatching { AppJson.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
    }

    /**
     * 落盘快照并返回判定结果。
     *
     * `SnapshotUpdate.Unchanged`（同日重复 / 日期回拨）**不改** `KEY_SNAPSHOTS`：跳过序列化与赋值（F9），
     * 只返回判定结果。是否产生磁盘写由 DataStore 内部相等判定决定，本类不承诺零磁盘写。
     * `Appended` / `Reset` 保持原逻辑（写入整条缓冲）。
     */
    suspend fun record(snapshot: DailySnapshot): SnapshotUpdate = withContext(io) {
        var applied: SnapshotUpdate = SnapshotUpdate.Unchanged
        dataStore.edit { prefs ->
            val buffer = prefs[KEY_SNAPSHOTS]?.let {
                runCatching { AppJson.decodeFromString(serializer, it) }.getOrDefault(emptyList())
            } ?: emptyList()
            when (val update = SnapshotRules.update(buffer, snapshot)) {
                SnapshotUpdate.Unchanged -> applied = update   // 键值保持原样（不编码、不赋值）
                is SnapshotUpdate.Appended -> {
                    applied = update
                    prefs[KEY_SNAPSHOTS] = AppJson.encodeToString(serializer, update.snapshots)
                }
                is SnapshotUpdate.Reset -> {
                    applied = update
                    prefs[KEY_SNAPSHOTS] = AppJson.encodeToString(serializer, update.snapshots)
                }
            }
        }
        applied
    }

    private companion object {
        val KEY_SNAPSHOTS = stringPreferencesKey("snapshots")
    }
}

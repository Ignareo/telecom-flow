package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.serial.AppJson
import com.keke.telecomflow.local.LocalDailyUsage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.time.Instant
import java.time.LocalDate

/**
 * 本机每日用量落盘（PLAN §9 折线图数据源）：键 `local_usage_daily_v1` 落在既有 **`dailyDataStore`**，
 * 不新增 preferences_pb、**不写 `snapshotStore`**（合成快照会污染小组件「今日已用」）。
 *
 * 值形如 `{"2026-12-01": 6801234, ...}`（KB）；只保留「上月 + 本月」最多 62 条，
 * `null`（当日无覆盖）不落盘；损坏按空 Map 处理，不清其它键。
 */
class LocalDailyUsageStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    private val serializer = MapSerializer(String.serializer(), Long.serializer())

    fun stream(): Flow<Map<LocalDate, Long?>> = dataStore.data.map { prefs -> decode(prefs[KEY_LOCAL_USAGE_DAILY]) }

    suspend fun read(): Map<LocalDate, Long?> = withContext(io) {
        decode(dataStore.data.first()[KEY_LOCAL_USAGE_DAILY])
    }

    /**
     * 写入一日/多日结果并返回实际落盘内容。
     *
     * - 以本次采样覆盖同日旧值，但 `null`（无覆盖）**不擦除**已存值；
     * - 写入前按 [LocalDailyUsage.trim] 裁到「上月 + 本月」窗口，最多 62 条。
     */
    suspend fun record(daily: Map<LocalDate, Long?>, now: Instant): Map<LocalDate, Long?> = withContext(io) {
        var applied: Map<LocalDate, Long?> = emptyMap()
        dataStore.edit { prefs ->
            val stored = decode(prefs[KEY_LOCAL_USAGE_DAILY])
            val incoming = daily.filterValues { it != null }
            val merged = LocalDailyUsage.trim(stored + incoming, now)
            applied = merged
            val encoded = merged
                .filterValues { it != null }
                .mapKeys { (date, _) -> date.toString() }
                .mapValues { (_, value) -> value!! }
            prefs[KEY_LOCAL_USAGE_DAILY] = AppJson.encodeToString(serializer, encoded)
        }
        applied
    }

    private fun decode(raw: String?): Map<LocalDate, Long?> {
        val value = raw ?: return emptyMap()
        return runCatching {
            AppJson.decodeFromString(serializer, value)
                .mapNotNull { (key, kb) ->
                    val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: return@mapNotNull null
                    date to kb
                }
                .toMap()
        }.getOrDefault(emptyMap())
    }

    private companion object {
        val KEY_LOCAL_USAGE_DAILY = stringPreferencesKey("local_usage_daily_v1")
    }
}

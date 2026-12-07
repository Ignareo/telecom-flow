package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.serial.AppJson
import com.keke.telecomflow.local.LocalUsageWrite
import com.keke.telecomflow.local.TodayLocalGap
import com.keke.telecomflow.local.TodayLocalGapRules
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 「今天已用」补量段落盘（PLAN §8.1）：单个 JSON 值，键 `local_today_gap_v1` 落在既有
 * **`dailyDataStore`**（不新增第 5 个 `preferences_pb`），与 `snapshots` / `local_usage_v1` 互不影响。
 *
 * - `read()` 损坏 / 缺失 → `null`，不清其它键（与 `LocalUsageStore` 同一手法）；
 * - `record()` 内部只走 [TodayLocalGapRules.decide]：`Kept` 时**不写该键**（零写），`Recorded` 时整条覆盖；
 * - 跨日旧值**不删除**：由 `TodayLocalGapRules.matchesDay` 判死（`GAP_STALE`），删掉反而丢失诊断信息。
 */
class TodayLocalGapStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun read(): TodayLocalGap? = withContext(io) {
        decode(dataStore.data.first()[KEY_TODAY_GAP])
    }

    /** UI 只读流（首页 / 小组件），不参与写入判定。 */
    fun stream(): Flow<TodayLocalGap?> = dataStore.data.map { prefs -> decode(prefs[KEY_TODAY_GAP]) }

    suspend fun record(incoming: TodayLocalGap): LocalUsageWrite = withContext(io) {
        var applied: LocalUsageWrite = LocalUsageWrite.Kept
        dataStore.edit { prefs ->
            val stored = decode(prefs[KEY_TODAY_GAP])
            val write = TodayLocalGapRules.decide(stored, incoming)
            applied = write
            if (write == LocalUsageWrite.Recorded) {
                prefs[KEY_TODAY_GAP] = AppJson.encodeToString(TodayLocalGap.serializer(), incoming)
            }
        }
        applied
    }

    private fun decode(raw: String?): TodayLocalGap? = raw?.let { value ->
        runCatching { AppJson.decodeFromString(TodayLocalGap.serializer(), value) }.getOrNull()
    }

    private companion object {
        val KEY_TODAY_GAP = stringPreferencesKey("local_today_gap_v1")
    }
}

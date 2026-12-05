package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.LocalUsageSnapshot
import com.keke.telecomflow.data.serial.AppJson
import com.keke.telecomflow.local.LocalUsageRules
import com.keke.telecomflow.local.LocalUsageWrite
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 本机用量落盘（PLAN §8）：单个 JSON 值，键 `local_usage_v1` 落在既有 **`dailyDataStore`**
 * （不新增第 5 个 `preferences_pb`），与 `snapshots` 键互不影响。
 *
 * - `read()` 损坏 / 缺失 → `null`，不清其它键（S11）；
 * - `record()` 内部只走 [LocalUsageRules.decide]：`Kept` 时**不写该键**（零写），`Recorded` 时整条覆盖；
 * - 写判定的时间参照是 `incoming.sampledAt`（Store 不注入时钟，避免多一个时间真源）。
 */
class LocalUsageStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun read(): LocalUsageSnapshot? = withContext(io) {
        decode(dataStore.data.first()[KEY_LOCAL_USAGE])
    }

    /** UI 只读流（首页卡片 / 设置页诊断区），不参与写入判定。 */
    fun stream(): Flow<LocalUsageSnapshot?> = dataStore.data.map { prefs -> decode(prefs[KEY_LOCAL_USAGE]) }

    suspend fun record(incoming: LocalUsageSnapshot): LocalUsageWrite = withContext(io) {
        var applied: LocalUsageWrite = LocalUsageWrite.Kept
        dataStore.edit { prefs ->
            val stored = decode(prefs[KEY_LOCAL_USAGE])
            val write = LocalUsageRules.decide(stored, incoming, incoming.sampledAt)
            applied = write
            if (write == LocalUsageWrite.Recorded) {
                prefs[KEY_LOCAL_USAGE] = AppJson.encodeToString(LocalUsageSnapshot.serializer(), incoming)
            }
        }
        applied
    }

    private fun decode(raw: String?): LocalUsageSnapshot? = raw?.let { value ->
        runCatching { AppJson.decodeFromString(LocalUsageSnapshot.serializer(), value) }.getOrNull()
    }

    private companion object {
        val KEY_LOCAL_USAGE = stringPreferencesKey("local_usage_v1")
    }
}

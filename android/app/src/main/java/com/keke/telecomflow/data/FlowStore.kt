package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** 展示数据：单 JSON 值整体读写；不含原始 JSON 与 token（N6）。 */
class FlowStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    val summary: Flow<FlowSummary?> = dataStore.data.map { prefs ->
        prefs[KEY_FLOW]?.let { raw ->
            runCatching { AppJson.decodeFromString(FlowSummary.serializer(), raw) }.getOrNull()
        }
    }

    suspend fun read(): FlowSummary? = withContext(io) { summary.first() }

    suspend fun write(value: FlowSummary) {
        withContext(io) {
            dataStore.edit { prefs ->
                prefs[KEY_FLOW] = AppJson.encodeToString(FlowSummary.serializer(), value)
            }
        }
    }

    private companion object {
        val KEY_FLOW = stringPreferencesKey("flow")
    }
}

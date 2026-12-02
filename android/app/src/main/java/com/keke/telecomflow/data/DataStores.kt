package com.keke.telecomflow.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore

// 顶层委托保证「同一文件只有一个 DataStore 实例」；文件名即 files/datastore/<name>.preferences_pb
val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "auth")
val Context.scheduleDataStore: DataStore<Preferences> by preferencesDataStore(name = "schedule")
val Context.flowDataStore: DataStore<Preferences> by preferencesDataStore(name = "flow")
val Context.dailyDataStore: DataStore<Preferences> by preferencesDataStore(name = "daily")

package com.keke.telecomflow

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import com.keke.telecomflow.ui.SettingsIntents
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.keke.telecomflow.ui.AppRoot
import com.keke.telecomflow.ui.TelecomFlowTheme
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val graph: AppGraph by lazy { (application as TelecomFlowApp).graph }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            // 拒绝 → 按「关」降级：cancel 常驻通知、App 内提示；不重复弹窗（PLAN §7.6）
            graph.notifier.onPermissionDenied()
        } else {
            graph.scope.launch { graph.setNotifications(true) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            // 主题切换只存在 UI 会话内（rememberSaveable 跨配置变更），不落盘、不动 ScheduleState
            val systemDark = isSystemInDarkTheme()
            var darkTheme by rememberSaveable { mutableStateOf(systemDark) }
            TelecomFlowTheme(darkTheme = darkTheme) {
                AppRoot(
                    graph = graph,
                    darkTheme = darkTheme,
                    onToggleTheme = { darkTheme = !darkTheme },
                    onRequestNotificationPermission = ::requestNotificationPermission,
                    onRequestExactAlarm = ::requestExactAlarm,
                    onRequestBatteryWhitelist = ::requestBatteryWhitelist,
                    onRequestNotificationSettings = ::requestNotificationSettings,
                )
            }
        }
        // 冷启动 / 回前台只补刷，不重排既有 alarm（PLAN §7.2 第 5 条）
        graph.scope.launch {
            try {
                graph.refreshCoordinator.request(Trigger.RESUME_UNLOCK)
            } catch (e: Exception) {
                Log.w(TAG, "前台补刷入队失败", e)
            }
        }
    }

    /** 只允许前台 Activity 申请；后台 Worker 只检测授权状态并降级（PLAN §7.6）。 */
    fun requestNotificationPermission() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** 精确刷新开关：只跳系统授权页，不静默申请（PLAN §7.7）。 */
    fun requestExactAlarm() {
        try {
            startActivity(SettingsIntents.exactAlarmRequest(packageName))
        } catch (e: Exception) {
            Log.w(TAG, "精确闹钟授权页不可用，跳应用详情页", e)
            runCatching { startActivity(SettingsIntents.appDetails(packageName)) }
                .onFailure { fallbackError -> Log.e(TAG, "应用详情页也不可用", fallbackError) }
        }
    }

    /** 电池优化白名单：只引导到系统列表页，不静默申请（PLAN §7.7）。 */
    fun requestBatteryWhitelist() {
        try {
            startActivity(SettingsIntents.batteryWhitelist())
        } catch (e: Exception) {
            Log.w(TAG, "电池优化页不可用，跳系统设置", e)
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                .onFailure { fallbackError -> Log.e(TAG, "系统设置页也不可用", fallbackError) }
        }
    }

    /** 通知设置：只跳本应用通知设置页，失败回落应用详情页（PLAN §7.6）。 */
    fun requestNotificationSettings() {
        try {
            startActivity(SettingsIntents.notificationSettings(packageName))
        } catch (e: Exception) {
            Log.w(TAG, "通知设置页不可用，跳应用详情页", e)
            runCatching { startActivity(SettingsIntents.appDetails(packageName)) }
                .onFailure { fallbackError -> Log.e(TAG, "应用详情页也不可用", fallbackError) }
        }
    }

    private companion object {
        const val TAG = "MainActivity"
    }
}

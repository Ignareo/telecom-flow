package com.keke.telecomflow.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.keke.telecomflow.AppGraph
import kotlinx.coroutines.launch

private enum class RootTab(val label: String) { HOME("首页"), IMPORT("导入"), SETTINGS("设置") }

/**
 * 三页导航：首页 / 导入页 / 设置页。
 * 读：`graph.flowSummary` 与 `graph.scheduleStore.state`（只渲染）；
 * 写：一律经 `AppGraph` 的设置写点，UI 不落盘、不自己算偏差。
 */
@Composable
fun AppRoot(
    graph: AppGraph,
    onRequestNotificationPermission: () -> Unit,
    onRequestExactAlarm: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by remember { mutableStateOf(RootTab.HOME) }
    val summary by graph.flowSummary.collectAsState(initial = null)
    val scheduleState by graph.scheduleStore.state.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val notificationGranted = remember {
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val exactAvailable = remember { runCatching { graph.alarmScheduler.canScheduleExactNow() }.getOrDefault(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        bottomBar = {
            NavigationBar {
                RootTab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = { Text(entry.label.take(1)) },
                        label = { Text(entry.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (tab) {
                RootTab.HOME -> HomeScreen(
                    graph = graph,
                    summary = summary,
                    onGoImport = { tab = RootTab.IMPORT },
                )
                RootTab.IMPORT -> ImportScreen(graph = graph)
                RootTab.SETTINGS -> SettingsScreen(
                    state = scheduleState,
                    notificationPermissionGranted = notificationGranted,
                    exactAlarmAvailable = exactAvailable,
                    onIntervalChange = { interval -> scope.launch { graph.applyInterval(interval) } },
                    onQuietToggle = { enabled -> scope.launch { graph.setQuietHours(enabled) } },
                    onNotifyToggle = { enabled ->
                        scope.launch { graph.setNotifications(enabled) }
                        if (enabled) onRequestNotificationPermission()
                    },
                    onExactToggle = { enabled ->
                        scope.launch { graph.setExactAlarm(enabled) }
                        if (enabled) onRequestExactAlarm()
                    },
                    onRequestExactAlarm = onRequestExactAlarm,
                    onRequestBatteryWhitelist = onRequestBatteryWhitelist,
                    onReimport = { tab = RootTab.IMPORT },
                )
            }
        }
    }

    // 通知权限只在 Activity 可见时申请，且只在「首次刷新成功后」申请一次（PLAN §7.6）；
    // 拒绝后不再自动弹窗，改由设置页给降级说明与系统设置入口
    var permissionAsked by remember { mutableStateOf(false) }
    LaunchedEffect(summary) {
        if (!permissionAsked && !notificationGranted && summary != null) {
            permissionAsked = true
            onRequestNotificationPermission()
        }
    }
}

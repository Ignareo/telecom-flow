package com.keke.telecomflow.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.R
import com.keke.telecomflow.local.UsageAccess
import kotlinx.coroutines.launch

private enum class RootTab(val label: String, val icon: Int) {
    HOME("首页", R.drawable.ic_home),
    IMPORT("导入", R.drawable.ic_import),
    SETTINGS("设置", R.drawable.ic_settings),
}

/**
 * 三页导航：首页 / 导入页 / 设置页。
 * 读：`graph.flowSummary`、`graph.scheduleStore.state`（只渲染）与两个系统授权状态；
 * 写：一律经 `AppGraph` 的设置写点，UI 不落盘、不自己算偏差。
 *
 * 通知权限 / 精确闹钟属于「用户随时可能去系统设置改」的外部状态：每次 ON_RESUME 重读，
 * 权限弹窗或系统设置返回后首页横幅与设置页说明立即同步（PLAN §7.6）。
 */
@Composable
fun AppRoot(
    graph: AppGraph,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestExactAlarm: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    onRequestNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by remember { mutableStateOf(RootTab.HOME) }
    val summary by graph.flowSummary.collectAsState(initial = null)
    val scheduleState by graph.scheduleStore.state.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var notificationGranted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var exactAvailable by remember {
        mutableStateOf(runCatching { graph.alarmScheduler.canScheduleExactNow() }.getOrDefault(false))
    }
    // 本机用量授权：用户随时可能去系统页改，与通知权限一样每次 ON_RESUME 重读
    var usageAccessGranted by remember { mutableStateOf(UsageAccess.hasAccess(context)) }
    val localUsage by graph.localUsageStore.stream().collectAsState(initial = null)
    val localDaily by graph.localDailyUsageStore.stream().collectAsState(initial = emptyMap())

    // 权限弹窗 / 系统设置返回都会触发 ON_RESUME：两个外部授权状态在这里重读，不能只 remember 一次
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationGranted =
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        exactAvailable = runCatching { graph.alarmScheduler.canScheduleExactNow() }.getOrDefault(false)
        usageAccessGranted = UsageAccess.hasAccess(context)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        bottomBar = {
            NavigationBar {
                RootTab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = { Icon(painterResource(entry.icon), contentDescription = null) },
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
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    summary = summary,
                    scheduleState = scheduleState,
                    localUsage = localUsage,
                    usageAccessGranted = usageAccessGranted,
                    onRequestUsageAccess = { context.openUsageAccessSettings() },
                    notificationGranted = notificationGranted,
                    onGoImport = { tab = RootTab.IMPORT },
                    onRequestNotificationSettings = onRequestNotificationSettings,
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
                        // 只在「开启开关且当前未授权」时跳系统授权页；已授权不再打断，关闭开关不跳
                        if (enabled && !exactAvailable) onRequestExactAlarm()
                    },
                    onWidgetOpacityChange = { pct -> scope.launch { graph.setWidgetOpacity(pct) } },
                    onWidgetShowTodayToggle = { enabled -> scope.launch { graph.setWidgetShowToday(enabled) } },
                    onWidgetShowRefreshToggle = { enabled -> scope.launch { graph.setWidgetShowRefresh(enabled) } },
                    onRequestExactAlarm = onRequestExactAlarm,
                    onRequestBatteryWhitelist = onRequestBatteryWhitelist,
                    onRequestNotificationSettings = onRequestNotificationSettings,
                    onReimport = { tab = RootTab.IMPORT },
                    onReconcileEqualChange = { kb -> scope.launch { graph.setReconcileEqualKb(kb) } },
                    usageAccessGranted = usageAccessGranted,
                    localUsage = localUsage,
                    localDaily = localDaily,
                    now = graph.clock.now(),
                    onRequestUsageAccess = { context.openUsageAccessSettings() },
                )
            }
        }
    }

    // 通知权限只在 Activity 可见时申请，且只在「首次刷新成功后」申请一次（PLAN §7.6）；
    // 拒绝后不再自动弹窗，改由设置页给降级说明与系统设置入口。
    // 去重位落在 ScheduleState.notificationPermissionAsked（持久化）：冷启动 / 配置变更都不会重问。
    var permissionRequestedInSession by remember { mutableStateOf(false) }
    LaunchedEffect(summary, scheduleState) {
        // 会话内幂等守卫：落盘是异步的，scheduleState 与会话标志之间存在窗口，靠它防重复触发
        if (permissionRequestedInSession) return@LaunchedEffect
        if (!shouldRequestNotificationPermission(scheduleState, notificationGranted, summary != null)) {
            return@LaunchedEffect
        }
        permissionRequestedInSession = true
        scope.launch { graph.scheduleStore.update { it.copy(notificationPermissionAsked = true) } }
        onRequestNotificationPermission()
    }
}

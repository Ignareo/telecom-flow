package com.keke.telecomflow.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.keke.telecomflow.AppGraph

private enum class RootTab(val label: String) { HOME("首页"), IMPORT("导入"), SETTINGS("设置") }

/**
 * 三页导航（M1 版）：首页 + 导入页可用，设置页是占位（M2 补全）。
 * 状态只读 `graph.flowSummary`；写操作一律经 `AppGraph`，UI 不自己算偏差。
 */
@Composable
fun AppRoot(
    graph: AppGraph,
    onRequestNotificationPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by remember { mutableStateOf(RootTab.HOME) }
    val summary by graph.flowSummary.collectAsState(initial = null)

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
                RootTab.SETTINGS -> Text("设置页在 M2 交付（间隔 / 静默期 / 通知 / 精确闹钟）")
            }
        }
    }

    // 通知权限（M1 仅在组件挂载时提示一次；M2 换成「首次刷新成功后」再申请）
    androidx.compose.runtime.LaunchedEffect(Unit) { onRequestNotificationPermission() }
}

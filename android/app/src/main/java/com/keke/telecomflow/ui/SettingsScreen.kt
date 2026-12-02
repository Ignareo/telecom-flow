package com.keke.telecomflow.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * 设置页（PLAN §7.1 / §7.6 / §7.7）：只渲染 + 回调，写操作全部交 `AppGraph`（UI 不自己落盘）。
 *
 * 通知关闭 / 权限被拒都在本页给出降级说明与入口，不反复弹窗；精确闹钟只跳系统授权页，
 * 是否真正可用由 `AlarmScheduler.canScheduleExactNow()` 决定并在下方标注。
 */
@Composable
fun SettingsScreen(
    state: ScheduleState?,
    notificationPermissionGranted: Boolean,
    exactAlarmAvailable: Boolean,
    onIntervalChange: (Duration) -> Unit,
    onQuietToggle: (Boolean) -> Unit,
    onNotifyToggle: (Boolean) -> Unit,
    onExactToggle: (Boolean) -> Unit,
    onRequestExactAlarm: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    onRequestNotificationSettings: () -> Unit,
    onReimport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state == null) {
        Text("状态读取中…", modifier = modifier.fillMaxSize().padding(16.dp))
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("刷新间隔", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Consts.INTERVAL_OPTIONS_MINUTES.forEach { minutes ->
                Button(
                    onClick = { onIntervalChange(Duration.ofMinutes(minutes)) },
                    enabled = state.baseInterval.toMinutes() != minutes,
                ) { Text("$minutes 分钟") }
            }
        }

        HorizontalDivider()
        ToggleRow(
            label = "夜间静默 ${Consts.QUIET_START_HOUR}:00–${Consts.QUIET_END_HOUR}:00",
            checked = state.quietHoursEnabled,
            onChange = onQuietToggle,
        )
        ToggleRow(
            label = "常驻通知",
            checked = state.notificationsEnabled,
            onChange = onNotifyToggle,
        )
        if (!state.notificationsEnabled) {
            Text(
                "通知已关闭：不建常驻通知、不启前台服务，但定时刷新继续。",
                style = MaterialTheme.typography.bodySmall,
            )
        } else if (!notificationPermissionGranted) {
            Text(
                "通知权限被拒：按「关」降级为「仅组件 + App 内」，定时刷新不受影响。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onRequestNotificationSettings, modifier = Modifier.fillMaxWidth()) {
                Text("去系统设置开启通知")
            }
        }

        HorizontalDivider()
        ToggleRow(
            label = "精确刷新（需系统授权）",
            checked = state.exactAlarmEnabled,
            onChange = onExactToggle,
        )
        Text(
            if (exactAlarmAvailable) {
                "精确闹钟可用；关闭或撤销时自动回落 setAndAllowWhileIdle，alarm 链不断。"
            } else {
                "精确闹钟不可用：已回落 setAndAllowWhileIdle。"
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = onRequestExactAlarm, modifier = Modifier.fillMaxWidth()) {
            Text("打开精确闹钟授权页")
        }

        HorizontalDivider()
        Button(onClick = onRequestBatteryWhitelist, modifier = Modifier.fillMaxWidth()) {
            Text("电池优化白名单引导")
        }
        Text(
            "不静默申请，只跳系统页；加入后间隔更接近设定值，未加入时功能不中断。",
            style = MaterialTheme.typography.bodySmall,
        )

        HorizontalDivider()
        Button(onClick = onReimport, modifier = Modifier.fillMaxWidth()) {
            Text("重新导入 token")
        }
        if (state.needsReimport) {
            Text("token 已失效，需要重新导入后才能恢复刷新。", style = MaterialTheme.typography.bodySmall)
        }

        HorizontalDivider()
        Text("下次 alarm：${state.nextAlarmAt.text()}", style = MaterialTheme.typography.bodySmall)
        Text("最近出网：${state.lastAttemptAt.text()}", style = MaterialTheme.typography.bodySmall)
        Text("最近成功：${state.lastSuccessAt.text()}", style = MaterialTheme.typography.bodySmall)
        Text("失败计数：${state.failStreak}", style = MaterialTheme.typography.bodySmall)
        state.nextEligibleAt?.let { eligible ->
            Text("退避至：${eligible.text()}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val ALARM_TEXT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

private fun Instant?.text(): String =
    this?.atZone(CN_ZONE)?.format(ALARM_TEXT_FORMAT) ?: "未排程"

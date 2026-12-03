package com.keke.telecomflow.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.R
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * 设置页（PLAN §7.1 / §7.6 / §7.7；原型 .set-row 行式排版）：
 * 标题 + 副标题，下面是「名称/描述在左、控件在右」的行列表，行间细线分隔。
 * 刷新间隔用一体式分段控件（seg），授权/引导类动作是描边小按钮，运行状态默认折叠。
 * 只渲染 + 回调，写操作全部交 `AppGraph`（UI 不自己落盘）。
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
            .padding(horizontal = 16.dp),
    ) {
        Text(
            "设置",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = 18.dp),
        )
        Text(
            "刷新与通知按你的节奏来，后台静默运行。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
        )

        SettingRow(name = "刷新间隔", desc = "到点自动拉取，不影响手动刷新") {
            SegControl(
                options = Consts.INTERVAL_OPTIONS_MINUTES,
                selectedMinutes = state.baseInterval,
                onSelect = onIntervalChange,
            )
        }
        SettingRow(name = "夜间静默", desc = "${Consts.QUIET_START_HOUR}:00 – ${Consts.QUIET_END_HOUR}:00 不刷新") {
            Switch(checked = state.quietHoursEnabled, onCheckedChange = onQuietToggle)
        }
        SettingRow(name = "常驻通知", desc = "锁屏也能看到剩余流量") {
            Switch(checked = state.notificationsEnabled, onCheckedChange = onNotifyToggle)
        }
        if (!state.notificationsEnabled) {
            SettingNote("通知已关闭：不建常驻通知、不启前台服务，但定时刷新继续。")
        } else if (!notificationPermissionGranted) {
            SettingNote("通知权限被拒：按「关」降级为「仅组件 + App 内」，定时刷新不受影响。")
            SettingRow(name = "通知权限", desc = "去系统设置开启通知") {
                SmallTextButton("去开启", onRequestNotificationSettings)
            }
        }

        SettingRow(
            name = "精确刷新",
            desc = if (exactAlarmAvailable) {
                "精确闹钟可用，到点即触发"
            } else {
                "精确闹钟不可用：已回落 setAndAllowWhileIdle"
            },
        ) {
            Switch(checked = state.exactAlarmEnabled, onCheckedChange = onExactToggle)
        }
        SettingRow(name = "精确闹钟授权", desc = "只跳转系统页，不静默申请") {
            SmallTextButton("去授权", onRequestExactAlarm)
        }
        SettingRow(name = "电池优化白名单", desc = "加入后刷新更接近设定间隔") {
            SmallTextButton("去设置", onRequestBatteryWhitelist)
        }
        SettingRow(
            name = "登录凭据",
            desc = if (state.needsReimport) "token 已失效，请重新导入" else "失效时重新导入 token",
        ) {
            SmallTextButton("重新导入", onReimport)
        }

        RuntimeStatusFold(state)
        // 底部留白，滚动到底不贴边
        Text("", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 24.dp))
    }
}

/**
 * 行式条目（原型 .set-row）：名称/描述在左，控件在右，行后细线。
 * 竖直 padding 对齐原型的 15px 行高节奏。
 */
@Composable
private fun SettingRow(
    name: String,
    desc: String,
    control: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 15.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text(
                desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        control()
    }
    HorizontalDivider()
}

/** 行下的补充说明（降级文案等），紧贴上一行。 */
@Composable
private fun SettingNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
    )
    HorizontalDivider()
}

/**
 * 刷新间隔分段控件（原型 .seg）：一体式描边圆角容器，选中项玉底墨字加粗，
 * 未选中透明底弱化字；点击当前选中项不触发回调。
 */
@Composable
private fun SegControl(
    options: List<Long>,
    selectedMinutes: Duration,
    onSelect: (Duration) -> Unit,
) {
    Row(
        modifier = Modifier
            .background(Color.Transparent, RoundedCornerShape(7.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(7.dp)),
    ) {
        options.forEach { minutes ->
            val selected = selectedMinutes.toMinutes() == minutes
            Text(
                text = "$minutes 分",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable(enabled = !selected) { onSelect(Duration.ofMinutes(minutes)) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** 描边小按钮（原型 .text-btn）：透明底 + 细线描边，hover/按压不换底色。 */
@Composable
private fun SmallTextButton(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(5.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** 运行状态（原型 details.fold + .diag）：默认折叠，展开为标签/数值两列对齐。 */
@Composable
private fun RuntimeStatusFold(state: ScheduleState) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.padding(top = 18.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("运行状态", style = MaterialTheme.typography.bodyMedium)
            Icon(
                painter = painterResource(
                    if (expanded) R.drawable.ic_collapse else R.drawable.ic_expand
                ),
                contentDescription = if (expanded) "收起" else "展开",
                modifier = Modifier.padding(end = 4.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DiagLine("下次 alarm", state.nextAlarmAt.text())
                DiagLine("最近出网", state.lastAttemptAt.text())
                DiagLine("最近成功", state.lastSuccessAt.text())
                DiagLine("失败计数", "${state.failStreak}")
                state.nextEligibleAt?.let { DiagLine("退避至", it.text()) }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun DiagLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}

private val ALARM_TEXT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

private fun Instant?.text(): String =
    this?.atZone(CN_ZONE)?.format(ALARM_TEXT_FORMAT) ?: "未排程"

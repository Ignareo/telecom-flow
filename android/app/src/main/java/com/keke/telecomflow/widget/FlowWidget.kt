package com.keke.telecomflow.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.keke.telecomflow.MainActivity
import com.keke.telecomflow.R
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.SnapshotRules
import com.keke.telecomflow.ui.agoText
import com.keke.telecomflow.ui.flowText
import com.keke.telecomflow.ui.gbText
import kotlinx.coroutines.flow.firstOrNull
import java.time.Instant

/**
 * 桌面小组件（2×1 / 4×1 共用一套布局，靠 `targetCellWidth/Height` 拉伸）。
 *
 * 只读缓存：`FlowStore` + `SnapshotStore`（今日口径）+ `ScheduleState.widget*` 外观镜像；
 * 断网时保留上次值，组件自己**不出网**、不读调度时间戳 / 闸门字段（PLAN §9 v2.0）。
 * 渲染输入先过 `resolveWidgetModel()`，这里只画模型。
 *
 * 热区：信息区（左列 / 今日列）→ 打开 App；右上图标（可隐藏）→ 静默 `MANUAL`
 * （`actionRunCallback`，不启动 Activity）。
 */
class FlowWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // 进程装配未完成 / 非本应用上下文时静默不渲染，不做硬强转（L7）
        val graph = (context.applicationContext as? TelecomFlowApp)?.graph ?: return
        val summary = runCatching { graph.flowStore.read() }.getOrNull()
        // 外观镜像只读 `state`（不触发 `load()` 的启动恢复）：显示用途，缺省走 WidgetModel 默认值
        val settings = runCatching { graph.scheduleStore.state.firstOrNull() }.getOrNull()
        val snapshots = runCatching { graph.snapshotStore.read() }.getOrDefault(emptyList())
        val now = graph.clock.now()
        // 今日已用 = 当月累计 − 当天首条快照（口径唯一实现 SnapshotRules，组件不重算）
        val todayUsedKb = summary?.let {
            SnapshotRules.todayUsedKb(snapshots, it.commonUsedKb, now.atZone(CN_ZONE).toLocalDate())
        }
        provideContent {
            FlowWidgetContent(resolveWidgetModel(summary, settings, todayUsedKb), now)
        }
    }
}

/** 卡片底色：`#101418` + 可调 alpha；文字与图标恒全不透明，透明只作用于底色。 */
private fun widgetBackgroundColor(opacityPct: Int): Color =
    Color(0xFF101418).copy(alpha = opacityPct / 100f)

/**
 * 布局刻意**不做嵌套热区**：整卡外层不挂 clickable，否则子热区（刷新键）在部分启动器上
 * 会被父级 action 吃掉，点刷新键就变成打开 App。可点区域全部平级：
 * - 信息区 Column → `actionStartActivity<MainActivity>()`（打开 App）
 * - 右侧 Image → `actionRunCallback<WidgetRefreshCallback>()`（静默 MANUAL，不启动 Activity）
 */
@Composable
private fun FlowWidgetContent(model: WidgetModel, now: Instant) {
    Row(
        modifier = GlanceModifier.fillMaxSize()
            .background(ColorProvider(widgetBackgroundColor(model.opacityPct)))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (model.showTodayColumn) {
            // 双列布局（PLAN §9 v2.0）：左列只占权重宽度，不用 fillMaxSize
            WidgetInfoColumn(
                modifier = GlanceModifier.defaultWeight(),
                label = "剩余",
                value = model.remainKb.gbText(),
                valueColor = ColorProvider(Color(0xFFFFFFFF)),
                footer = model.fetchedAt.agoText(now),
            )
            WidgetInfoColumn(
                modifier = GlanceModifier.padding(start = 16.dp),
                label = "今日已用",
                value = model.todayUsedKb.flowText(),
                // 琥珀 = App 首页「今日用量」语义色（ui/Theme.kt#AppColors 同源）
                valueColor = ColorProvider(Color(0xFFF9A825)),
                footer = null,
            )
        } else {
            // 单值布局（关闭「显示今日用量」时）：主值 + 更新时间，无标签
            Column(
                modifier = GlanceModifier.defaultWeight()
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = model.remainKb.gbText(),
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = ColorProvider(Color(0xFFFFFFFF)),
                    ),
                )
                Text(
                    // fetchedAt 为 null 时 `agoText` 自身返回「尚无数据」，不在这里再兜一层（不可达分支）
                    text = model.fetchedAt.agoText(now),
                    style = TextStyle(fontSize = 10.sp, color = ColorProvider(Color(0xFF88909A))),
                )
            }
        }
        if (model.showRefreshIcon) {
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "刷新",
                modifier = GlanceModifier.size(24.dp)
                    .padding(start = 12.dp)
                    .clickable(actionRunCallback<WidgetRefreshCallback>()),
            )
        }
    }
}

/** 信息列（PLAN §9 v2.0）：标签 + 值（+ 可选脚注），整列打开 App。 */
@Composable
private fun WidgetInfoColumn(
    modifier: GlanceModifier,
    label: String,
    value: String,
    valueColor: ColorProvider,
    footer: String?,
) {
    Column(
        modifier = modifier.clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 10.sp, color = ColorProvider(Color(0xFF88909A))),
        )
        Text(
            text = value,
            style = TextStyle(
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor,
            ),
            modifier = GlanceModifier.padding(top = 2.dp),
        )
        footer?.let {
            Text(
                text = it,
                style = TextStyle(fontSize = 10.sp, color = ColorProvider(Color(0xFF88909A))),
                modifier = GlanceModifier.padding(top = 2.dp),
            )
        }
    }
}

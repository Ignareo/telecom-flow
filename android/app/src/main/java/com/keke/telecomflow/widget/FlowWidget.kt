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
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.agoText
import com.keke.telecomflow.ui.gbText
import java.time.Instant

/**
 * 桌面小组件（2×1 / 4×1 共用一套布局，靠 `targetCellWidth/Height` 拉伸）。
 *
 * 只读 `FlowStore` 缓存：断网时保留上次值，组件自己**不出网**、不读 `ScheduleState`。
 * 两个热区：主体 → 打开 App；右上图标 → 静默 `MANUAL`（`actionRunCallback`，不启动 Activity）。
 */
class FlowWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // 进程装配未完成 / 非本应用上下文时静默不渲染，不做硬强转（L7）
        val graph = (context.applicationContext as? TelecomFlowApp)?.graph ?: return
        val summary = runCatching { graph.flowStore.read() }.getOrNull()
        // 「上次更新」用可注入时钟，与通知/UI 同源（不在组件里另起 Instant.now()）
        provideContent { FlowWidgetContent(summary, graph.clock.now()) }
    }
}

/**
 * 布局刻意**不做嵌套热区**：整卡外层不挂 clickable，否则子热区（刷新键）在部分启动器上
 * 会被父级 action 吃掉，点刷新键就变成打开 App。主体与刷新键是两个平级可点区域：
 * - 左侧 Column → `actionStartActivity<MainActivity>()`（打开 App）
 * - 右侧 Image  → `actionRunCallback<WidgetRefreshCallback>()`（静默 MANUAL，不启动 Activity）
 */
@Composable
private fun FlowWidgetContent(summary: FlowSummary?, now: Instant) {
    Row(
        modifier = GlanceModifier.fillMaxSize()
            .background(ColorProvider(Color(0xFF101418)))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 热区 1：左侧信息区 → 打开 App 首页（不覆盖右侧图标）
        Column(
            // 只占权重宽度，不用 fillMaxSize：否则几何上与右侧图标重叠，点击会被主体热区吃掉
            modifier = GlanceModifier.defaultWeight()
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = summary?.commonBalanceKb.gbText(),
                style = TextStyle(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = ColorProvider(Color(0xFFFFFFFF)),
                ),
            )
            Text(
                // summary 为 null 时 `agoText` 自身返回「尚无数据」，不在这里再兜一层（不可达分支）
                text = summary?.fetchedAt.agoText(now),
                style = TextStyle(fontSize = 10.sp, color = ColorProvider(Color(0xFF88909A))),
            )
        }
        // 热区 2：右上刷新键 → 静默 MANUAL（actionRunCallback 不会启动 Activity）
        Image(
            provider = ImageProvider(R.drawable.ic_refresh),
            contentDescription = "刷新",
            modifier = GlanceModifier.size(24.dp)
                .clickable(actionRunCallback<WidgetRefreshCallback>()),
        )
    }
}

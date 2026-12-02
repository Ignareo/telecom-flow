package com.keke.telecomflow.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.worker.Trigger

/** 组件刷新键：走 `MANUAL` 入队（静默，不打开 App），闸门与落盘顺序由 Coordinator 统一负责。 */
class WidgetRefreshCallback : ActionCallback {

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        // 进程装配未完成 / 非本应用上下文时静默不处理，不做硬强转（L7）
        val graph = (context.applicationContext as? TelecomFlowApp)?.graph ?: return
        // 只入队 MANUAL：actionRunCallback 本身不启动 Activity（不闪屏）。
        // 刷新完成由 Worker 成功路径的 `updateWidgets()` 落盘；这里在请求后补一次渲染，
        // 让「上次更新」文案立刻反映本次触发，即使入队被 KEEP 合并也不会看起来没响应。
        graph.refreshCoordinator.request(Trigger.MANUAL)
        try {
            FlowWidget().updateAll(context)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "刷新键触发后重绘组件失败（保留上次值）", e)
        }
    }

    private companion object {
        const val TAG = "WidgetRefreshCallback"
    }
}

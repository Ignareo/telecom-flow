package com.keke.telecomflow.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.worker.Trigger

/** 组件刷新键：走 `MANUAL` 入队（静默，不打开 App），闸门与落盘顺序由 Coordinator 统一负责。 */
class WidgetRefreshCallback : ActionCallback {

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val graph = (context.applicationContext as TelecomFlowApp).graph
        graph.refreshCoordinator.request(Trigger.MANUAL)
    }
}

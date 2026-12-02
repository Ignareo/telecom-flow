package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 开机 / 应用被替换后重建调度链（PLAN §7.2）。
 *
 * 顺序固定：先恢复调度状态（`load()` 内部幂等恢复）→ 重建 alarm → 无条件入队一次 BOOT 刷新。
 * 全部在 `goAsync` + IO 上跑，收尾一定 `finish()`；alarm 链断了才是真故障，因此重建失败只记日志、不抛。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val pending = goAsync()
        val app = context.applicationContext as TelecomFlowApp
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                    app.graph.scheduleStore.load()
                    app.graph.alarmScheduler.scheduleQuietly()
                    app.graph.refreshOnce()          // BOOT 触发一次，闸门（静默期/退避）在 Coordinator 块补齐
                }
            } catch (e: Exception) {
                Log.w(TAG, "BOOT 恢复失败", e)
            } finally {
                withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) { app.graph.alarmScheduler.scheduleQuietly() }
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
        )
    }
}

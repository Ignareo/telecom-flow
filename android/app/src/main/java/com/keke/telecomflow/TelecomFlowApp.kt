package com.keke.telecomflow

import android.app.Application
import android.util.Log
import kotlinx.coroutines.launch

/**
 * 应用进程入口：只装配 `AppGraph`，主线程不做 I/O。
 *
 * 进程启动后由后台协程完成两件事（不依赖 Activity 是否可见）：
 * 1. 调度状态幂等恢复（N12）；
 * 2. 按当前 `baseInterval` 用 `UPDATE` 重排 periodic 自恢复链（改间隔后不丢任务）。
 */
class TelecomFlowApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)

        graph.scope.launch {
            try {
                graph.scheduleStore.recoverIfNeeded()
            } catch (e: Exception) {
                Log.w(TAG, "启动恢复失败（下次 load() 会再试）", e)
            }
        }
        graph.scope.launch {
            try {
                graph.workEnqueuer.ensurePeriodic(graph.scheduleStore.load().baseInterval)
            } catch (e: Exception) {
                Log.w(TAG, "periodic 重排失败", e)
            }
        }
        // 回连补刷：注册失败只记日志，不影响 alarm / periodic 主链（PLAN §7.9）
        try {
            graph.networkMonitor.start()
        } catch (e: Exception) {
            Log.w(TAG, "回连回调注册失败", e)
        }
    }

    private companion object {
        const val TAG = "TelecomFlowApp"
    }
}

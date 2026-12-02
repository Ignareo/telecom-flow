package com.keke.telecomflow.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.keke.telecomflow.worker.RefreshCoordinator
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 回连事件 → `Trigger.CONNECTIVITY` 的唯一去重层（纯 Kotlin，可单测）。
 *
 * 系统在切网 / 回连 / Wi-Fi 与蜂窝互换时会连续回调多次；这里用「同一时刻只允许一个
 * CONNECTIVITY 请求在途」把抖动合并成一次。真正的节奏控制（静默期 / 退避 / 最小间隔 /
 * 30 秒防抖）仍由权威闸门负责——本类不读、不写任何调度状态。
 */
class ConnectivityDispatcher(
    private val scope: CoroutineScope,
    private val request: suspend (Trigger) -> Unit,
    private val onMerged: () -> Unit = {},
    private val onFailure: (Throwable) -> Unit = {},
) {

    private val inFlightInProgress = AtomicBoolean(false)

    /** 在途标志只用于合并抖动，不是闸门状态。 */
    val inFlight: Boolean get() = inFlightInProgress.get()

    fun onAvailable() {
        if (!inFlightInProgress.compareAndSet(false, true)) {
            onMerged()
            return
        }
        scope.launch {
            try {
                request(Trigger.CONNECTIVITY)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e)          // 回连补刷失败不得拖垮进程；链路由 alarm / periodic 兜底
            } finally {
                inFlightInProgress.set(false)
            }
        }
    }
}

/**
 * 回连补刷（PLAN §7.3 / §7.9 / S14）：只在进程存活期间有效。
 *
 * 进程被杀后回调随进程消失——**明确不承诺**即时补刷，等下一次 alarm / periodic 到点（S14 的负向面）。
 * 注册失败只记日志，不影响 alarm 与 periodic 主链。
 */
class NetworkMonitor(
    private val context: Context,
    scope: CoroutineScope,
    coordinator: RefreshCoordinator,
) {

    private val dispatcher = ConnectivityDispatcher(
        scope = scope,
        request = { trigger -> coordinator.request(trigger) },
        onMerged = { Log.i(TAG, "回连抖动合并：上一次 CONNECTIVITY 请求仍在途") },
        onFailure = { e -> Log.w(TAG, "回连补刷入队失败", e) },
    )

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            dispatcher.onAvailable()
        }
    }

    /** 唯一注册点：`TelecomFlowApp.onCreate()`。重复调用会覆盖同一回调实例，不堆重复回调。 */
    fun start() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w(TAG, "注册 NetworkCallback 失败，回连补刷不可用", it) }
    }

    fun stop() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
            .onFailure { Log.w(TAG, "注销 NetworkCallback 失败", it) }
    }

    private companion object {
        const val TAG = "NetworkMonitor"
    }
}

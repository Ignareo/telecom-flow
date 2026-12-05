package com.keke.telecomflow.local

import android.app.AppOpsManager
import android.content.Context
import android.os.Process

/**
 * 「使用情况访问」权限探测（`PACKAGE_USAGE_STATS` appop）。
 *
 * 只读、无副作用、不写任何状态：未授予时采样器直接映射 `NO_USAGE_ACCESS`，不调 nsm
 * （避免每次刷新都刷一条 SecurityException 栈）；也不做 appops 反射自授（三方无权限且属越权）。
 */
object UsageAccess {

    /**
     * appops `GET_USAGE_STATS` 是否 `MODE_ALLOWED`；取不到服务时按未授予处理。
     *
     * API 37 起 `checkOp*` / `unsafeCheckOp*` 整族被标记 deprecated（替代 API 仅系统可用），
     * 三方 App 探测「使用情况访问」仍只有这一条路（design §1.2）；只读、无副作用。
     */
    @Suppress("DEPRECATION")
    fun hasAccess(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }
}

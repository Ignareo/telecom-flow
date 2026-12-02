package com.keke.telecomflow.cache

import android.util.Log
import java.io.File

/**
 * 原始响应缓存（PLAN §8 / §16.1 / §16.3 / N6）：只在 debug 落地，用于取证与字段对账。
 *
 * 边界（刻意收窄）：
 * - 仅 `RAW_CACHE_ENABLED=true`（debug）时写；release / releaseLike 由 BuildConfig 关闭，一行不落；
 * - 只是「最后一次响应原文」的旁路文件，**不参与渲染、不参与分类、不做任何解析**；
 * - 先写同目录临时文件再 rename，避免进程被杀留下半截 JSON；
 * - 任何异常只记日志，绝不影响出网链路（缓存失败一次刷新仍应成功）。
 */
class RawCache(
    private val file: File,
    private val enabled: Boolean,
) {

    /** 保存最后一次原始响应；`enabled=false` 或空响应直接返回。 */
    fun save(raw: String) {
        if (!enabled || raw.isEmpty()) return
        val tmp = File(file.parentFile, file.name + TMP_SUFFIX)
        try {
            file.parentFile?.mkdirs()
            tmp.writeText(raw)
            if (tmp.renameTo(file)) return
            // rename 失败（目标已被占用等）：删目标后重试一次，仍失败就放弃本次缓存
            if (file.exists() && file.delete() && tmp.renameTo(file)) return
            Log.w(TAG, "缓存落盘失败：${file.name}")
        } catch (e: Exception) {
            Log.w(TAG, "缓存写入异常（忽略）：${e.javaClass.simpleName}")
        } finally {
            // 无论成功与否都不留临时文件（成功时 rename 已移走）
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        /** 临时文件后缀：与目标同目录，rename 才是原子替换。 */
        const val TMP_SUFFIX = ".tmp"

        private const val TAG = "RawCache"
    }
}

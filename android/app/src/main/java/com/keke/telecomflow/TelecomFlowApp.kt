package com.keke.telecomflow

import android.app.Application

/**
 * 应用进程入口。
 *
 * M1：只装配 `AppGraph`，不在主线程做 I/O、不触发后台恢复；
 * M2 在此补 `recoverIfNeeded()` / `ensurePeriodic()` / `networkMonitor.start()`（§6.1）。
 */
class TelecomFlowApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

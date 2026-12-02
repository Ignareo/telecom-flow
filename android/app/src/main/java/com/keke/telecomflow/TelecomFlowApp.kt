package com.keke.telecomflow

import android.app.Application

/**
 * 应用进程入口。
 *
 * M0 只是可启动的空壳：建通知渠道、装配 `AppGraph`、触发一次静默恢复
 * 由 M1 按 §6.1 落地，本阶段不做任何 IO，保证冷启动零副作用。
 */
class TelecomFlowApp : Application()

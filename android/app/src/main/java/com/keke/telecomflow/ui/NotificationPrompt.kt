package com.keke.telecomflow.ui

import com.keke.telecomflow.data.model.ScheduleState

/**
 * 通知权限自动申请门（PLAN §7.6），纯函数，便于矩阵单测。
 *
 * 规则：只在**前台 Activity 组合内**、**首次刷新成功之后**申请一次；
 * 用户拒绝后不再自动弹窗（改由设置页给降级说明与系统设置入口）。
 * 因此五个条件全部满足才返回 true：
 *
 * 1. [state] 非空：调度状态还没读到时不能判定开关/是否已问过；
 * 2. [hasSummary]：首次刷新成功后才有可展示的内容，之前弹窗没有上下文；
 * 3. `!granted`：已授权无需再问；
 * 4. `state.notificationsEnabled`：用户主动关掉通知后不再打扰；
 * 5. `!state.notificationPermissionAsked`：持久化的「已问过一次」去重位，
 *    进程重启/配置变更都不会重复弹窗（旧实现用 rememberSaveable，冷启动会重问）。
 */
internal fun shouldRequestNotificationPermission(
    state: ScheduleState?,
    granted: Boolean,
    hasSummary: Boolean,
): Boolean = state != null &&
    hasSummary &&
    !granted &&
    state.notificationsEnabled &&
    !state.notificationPermissionAsked

package com.keke.telecomflow.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 深浅双主题（首页设计 token）。语义色两套一致：玉色=剩余/安全、琥珀=今日用量、
 * 珊瑚=告警/预计用尽；具体 hex 随底色调整对比度。状态色仍由 PlanCalculator 给出，
 * 本文件只定义主题底色与语义色，不改显示口径。
 */
object AppColors {
    val DarkInk = Color(0xFF0B1416)
    val DarkPanel = Color(0xFF142225)
    val DarkTrack = Color(0xFF18292C)
    val DarkLine = Color(0xFF263A3D)
    val DarkText = Color(0xFFEAF1EE)
    val DarkMuted = Color(0xFF839C9A)
    val DarkJade = Color(0xFF7BD8B4)
    val DarkAmber = Color(0xFFF0B563)
    val DarkCoral = Color(0xFFFF8A70)
    /** 深底容器层：导航选中胶囊 / 按钮底，玉色低饱和变体，不引入新色相。 */
    val DarkJadeContainer = Color(0xFF1E3B34)
    val DarkOnJadeContainer = Color(0xFF7BD8B4)

    val LightInk = Color(0xFFF4F7F5)
    val LightPanel = Color(0xFFFFFFFF)
    val LightTrack = Color(0xFFEAF0ED)
    val LightLine = Color(0xFFD3DEDA)
    val LightText = Color(0xFF152526)
    val LightMuted = Color(0xFF68807E)
    val LightJade = Color(0xFF168A67)
    val LightAmber = Color(0xFFA96614)
    val LightCoral = Color(0xFFD4533A)
    /** 浅底容器层：卡片表面与导航胶囊，白→玉灰梯度，杜绝 M3 默认紫。 */
    val LightSurfaceLow = Color(0xFFF7FAF8)
    val LightSurfaceContainer = Color(0xFFEDF2EF)
    val LightSurfaceHigh = Color(0xFFE4ECE8)
    val LightJadeContainer = Color(0xFFDCF0E7)
    val LightOnJadeContainer = Color(0xFF0F5C46)
}

/** 主题色由系统 setting 决定；状态色集中在 PlanCalculator.statusColorArgb，不另立色板。 */
@Composable
fun TelecomFlowTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) {
        darkColorScheme(
            primary = AppColors.DarkJade,
            onPrimary = AppColors.DarkInk,
            primaryContainer = AppColors.DarkJadeContainer,
            onPrimaryContainer = AppColors.DarkOnJadeContainer,
            secondary = AppColors.DarkAmber,
            onSecondary = AppColors.DarkInk,
            secondaryContainer = AppColors.DarkJadeContainer,
            onSecondaryContainer = AppColors.DarkText,
            error = AppColors.DarkCoral,
            onError = AppColors.DarkInk,
            background = AppColors.DarkInk,
            onBackground = AppColors.DarkText,
            surface = AppColors.DarkPanel,
            onSurface = AppColors.DarkText,
            surfaceVariant = AppColors.DarkTrack,
            onSurfaceVariant = AppColors.DarkMuted,
            surfaceTint = AppColors.DarkPanel,
            surfaceContainerLowest = AppColors.DarkInk,
            surfaceContainerLow = AppColors.DarkPanel,
            surfaceContainer = AppColors.DarkPanel,
            surfaceContainerHigh = AppColors.DarkTrack,
            surfaceContainerHighest = AppColors.DarkTrack,
            outline = AppColors.DarkLine,
            outlineVariant = AppColors.DarkLine,
        )
    } else {
        lightColorScheme(
            primary = AppColors.LightJade,
            onPrimary = AppColors.LightInk,
            primaryContainer = AppColors.LightJadeContainer,
            onPrimaryContainer = AppColors.LightOnJadeContainer,
            secondary = AppColors.LightAmber,
            onSecondary = AppColors.LightInk,
            secondaryContainer = AppColors.LightTrack,
            onSecondaryContainer = AppColors.LightOnJadeContainer,
            error = AppColors.LightCoral,
            onError = AppColors.LightInk,
            background = AppColors.LightInk,
            onBackground = AppColors.LightText,
            surface = AppColors.LightPanel,
            onSurface = AppColors.LightText,
            surfaceVariant = AppColors.LightTrack,
            onSurfaceVariant = AppColors.LightMuted,
            surfaceTint = AppColors.LightInk,
            surfaceContainerLowest = AppColors.LightPanel,
            surfaceContainerLow = AppColors.LightSurfaceLow,
            surfaceContainer = AppColors.LightSurfaceContainer,
            surfaceContainerHigh = AppColors.LightSurfaceHigh,
            surfaceContainerHighest = AppColors.LightSurfaceHigh,
            outline = AppColors.LightLine,
            outlineVariant = AppColors.LightLine,
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

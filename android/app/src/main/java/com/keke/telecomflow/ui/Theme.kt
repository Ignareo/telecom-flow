package com.keke.telecomflow.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

/** 单一主题；状态色集中在 PlanCalculator.statusColorArgb，不另立色板。 */
@Composable
fun TelecomFlowTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), content = content)
}

package com.keke.telecomflow

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.keke.telecomflow.ui.AppRoot
import com.keke.telecomflow.ui.TelecomFlowTheme

class MainActivity : ComponentActivity() {

    private val graph: AppGraph by lazy { (application as TelecomFlowApp).graph }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* M2 在此把拒绝结果交给 OngoingNotifier 降级 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            TelecomFlowTheme {
                AppRoot(graph = graph, onRequestNotificationPermission = ::requestNotificationPermission)
            }
        }
    }

    /** 只允许前台 Activity 申请；后台 Worker 只检测授权状态并降级（PLAN §7.6）。 */
    fun requestNotificationPermission() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

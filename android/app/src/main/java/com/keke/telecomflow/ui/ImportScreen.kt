package com.keke.telecomflow.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.data.ImportResult
import com.keke.telecomflow.data.PayloadParser
import kotlinx.coroutines.launch

@Composable
fun ImportScreen(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var importedPhone by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("把电脑端 get_token.py 打印的 JSON 粘贴到这里（唯一导入路径）")
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 6,
            label = { Text("token_v2.json 内容") },
        )
        Button(
            onClick = {
                scope.launch {
                    when (val result = PayloadParser.parse(text, graph.clock.now())) {
                        is ImportResult.Rejected -> {
                            message = "导入失败：${result.field ?: "-"} ${result.message}"
                            importedPhone = null            // 旧凭据保持原样（N8）
                        }
                        is ImportResult.Ok -> {
                            graph.authStore.write(result.credential)
                            // PLAN §5.5 第 3 步：复位调度状态并 ack 本次 importId（幂等恢复的对应写点）
                            graph.scheduleStore.update {
                                it.copy(
                                    needsReimport = false,
                                    reimportPrompted = false,
                                    failStreak = 0,
                                    nextEligibleAt = null,
                                    acknowledgedImportId = result.credential.importId,
                                )
                            }
                            // M2 后续：alarmScheduler.schedule() 让下一次 alarm 立即恢复出网
                            importedPhone = result.credential.phone
                            message = result.warnings.joinToString("；").ifEmpty { "导入成功" }
                            clearClipboardIfEquals(context, text)
                            text = ""
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("导入") }

        importedPhone?.let { Text("已导入号码：$it") }
        message?.let { Text(it) }
    }
}

/** 只有主剪贴板文本与刚导入的 JSON 全等时才清除（P10）。 */
fun clearClipboardIfEquals(context: Context, importedJson: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val current = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
    if (current == importedJson) {
        clipboard.clearPrimaryClip()
    }
}

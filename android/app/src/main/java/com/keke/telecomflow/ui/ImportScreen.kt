package com.keke.telecomflow.ui

import android.content.ClipboardManager
import android.content.Context
import android.util.Log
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ImportScreen(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var importedPhone by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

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
            enabled = !busy,
            onClick = {
                busy = true
                scope.launch {
                    try {
                        when (val result = PayloadParser.parse(text, graph.clock.now())) {
                            is ImportResult.Rejected -> {
                                message = "导入失败：${result.field ?: "-"} ${result.message}"
                                importedPhone = null            // 旧凭据保持原样（N8）
                            }
                            is ImportResult.Ok -> {
                                // 三步写序（写凭据 → 复位调度并 ack → 重排 alarm）只有 AppGraph 一个入口：
                                // 内部 withContext(NonCancellable)，页面 scope 取消不会把写序截断在中间。
                                // 任一步失败即中止后续写并上抛，这里只负责显示失败、不做成功收尾。
                                try {
                                    graph.importCredential(result.credential)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    message = "导入失败：${e.javaClass.simpleName}"
                                    return@launch
                                }
                                // 只有三步全部成功才走成功收尾（清剪贴板 / 清输入框）
                                importedPhone = result.credential.phone
                                message = result.warnings.joinToString("；").ifEmpty { "导入成功" }
                                clearClipboardIfEquals(context, text)
                                text = ""
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        message = "导入失败：${e.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "导入中…" else "导入") }

        importedPhone?.let { Text("已导入号码：$it") }
        message?.let { Text(it) }
    }
}

private const val TAG = "ImportScreen"

/**
 * 只有主剪贴板文本与刚导入的 JSON 全等时才清除（P10）。
 *
 * 清理是**成功收尾的附带动作**：系统剪贴板可能抛 `SecurityException`（后台/受限访问）、
 * `IllegalStateException`（IPC 异常）等，任何异常都只记日志，绝不能覆盖已经设置的「导入成功」文案。
 */
fun clearClipboardIfEquals(context: Context, importedJson: String) {
    clearClipboardSafely(
        loadClipboard = { context.getSystemService(ClipboardManager::class.java) },
        importedJson = importedJson,
    )
}

/** [clearClipboardIfEquals] 的可测内核：`loadClipboard` 注入，便于在 JVM 单测里覆盖抛异常路径。 */
internal fun clearClipboardSafely(loadClipboard: () -> ClipboardManager?, importedJson: String) {
    runCatching {
        val clipboard = loadClipboard() ?: return@runCatching
        val current = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (current == importedJson) {
            clipboard.clearPrimaryClip()
        }
    }.onFailure { Log.w(TAG, "清理剪贴板失败（不影响导入结果）", it) }
}

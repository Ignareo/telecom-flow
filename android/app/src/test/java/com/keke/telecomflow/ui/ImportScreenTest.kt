package com.keke.telecomflow.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F4 剪贴板收尾不覆盖成功文案（P10）。
 *
 * 机制：`clearClipboardIfEquals` 只是**成功收尾的附带动作**——它抛异常会被 `ImportScreen`
 * 外层 catch 抓成「导入失败」，把已经设置的「导入成功」文案覆盖掉。
 * 因此内核 `clearClipboardSafely` 必须把任何异常吞掉（只记日志）。
 * 这里断言的是「异常不外泄」这一状态前提，以及由此得到的文案不变。
 */
class ImportScreenTest {

    /** 复刻 ImportScreen 成功分支的顺序：先设成功文案，再清剪贴板。 */
    private fun runSuccessFlow(loadClipboard: () -> android.content.ClipboardManager?): String {
        var message = "导入成功"
        try {
            clearClipboardSafely(loadClipboard = loadClipboard, importedJson = "{\"token\":\"<TOKEN>\"}")
        } catch (e: Exception) {
            message = "导入失败：${e.javaClass.simpleName}"
        }
        return message
    }

    @Test
    fun clipboardSecurityException_doesNotOverwriteSuccessMessage() {
        val message = runSuccessFlow { throw SecurityException("clipboard 访问被拒") }

        assertEquals("导入成功", message)
    }

    @Test
    fun clipboardRuntimeException_doesNotOverwriteSuccessMessage() {
        val message = runSuccessFlow { throw IllegalStateException("剪贴板 IPC 异常") }

        assertEquals("导入成功", message)
    }

    @Test
    fun clipboardUnavailable_isNoOp() {
        // 服务缺失（JVM 单测 / 极简设备）不能抛，也不能影响成功文案
        assertEquals("导入成功", runSuccessFlow { null })
    }
}

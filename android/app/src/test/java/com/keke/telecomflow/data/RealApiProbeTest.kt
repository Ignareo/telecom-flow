package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.serial.AppJson
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.OkHttpTelecomApi
import com.keke.telecomflow.ui.gbText
import com.keke.telecomflow.ui.minuteText
import com.keke.telecomflow.ui.yuanText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * 真实链路探针（默认跳过，只在显式设了 `REAL_PROBE=1` 时跑）。
 *
 * 用法：`REAL_PROBE=1 gw <repo>/android :app:testDebugUnitTest --tests "*.RealApiProbeTest"`
 * 前置：仓库根的 `tools/token_v2.json`（600，不入库）存在。
 *
 * 它做的事与 App 内「导入 → 立即刷新」完全同一条链：payload → PayloadParser → AuthCredential
 * → OkHttpTelecomApi → ApiClassifier → FlowParser → ui/Format 的显示串。
 * **不打印 token**；只打印数值与显示串，用于「API 原值 → 期望显示 → 实际显示」对账。
 */
class RealApiProbeTest {

    private val tokenFile = File("../../tools/token_v2.json")

    @Test
    fun realQuery_matchesHomeFormatting() {
        assumeTrue("未设置 REAL_PROBE=1，跳过真实链路探针", System.getenv("REAL_PROBE") == "1")
        assumeTrue("缺少 tools/token_v2.json", tokenFile.isFile)

        val raw = tokenFile.readText()
        val parsed = PayloadParser.parse(raw, Instant.now())
        assertTrue("token_v2.json 未通过导入校验：$parsed", parsed is ImportResult.Ok)
        val credential: AuthCredential = (parsed as ImportResult.Ok).credential

        val outcome = runBlocking { OkHttpTelecomApi().query(credential, Instant.now()) }
        assertTrue("请求失败：$outcome", outcome is ApiOutcome.Success)
        val summary = FlowParser.parse((outcome as ApiOutcome.Success).payload, credential.phone, Instant.now())
        checkNotNull(summary) { "响应结构不完整" }

        println("=== API 原值 / 首页显示串 ===")
        println("剩余通用流量  ${summary.commonBalanceKb} KB → ${summary.commonBalanceKb.gbText()}")
        println("已用通用流量  ${summary.commonUsedKb} KB → ${summary.commonUsedKb.gbText()}")
        println("派生总量      ${summary.commonTotalKb} KB → ${summary.commonTotalKb.gbText()}")
        println("当前欠费      arrear=${summary.arrearYuan} balance=${summary.balanceYuan} → ${summary.arrearYuan.yuanText()}")
        println("剩余通用语音  ${summary.voiceGeneralBalanceMin} 分钟 → ${summary.voiceGeneralBalanceMin.minuteText()}")
        println("专用语音      ${summary.voiceDedicatedBalanceMin} 分钟 → ${summary.voiceDedicatedBalanceMin.minuteText()}")
        println("语音合计      ${summary.voiceBalanceMin} 分钟（voiceDataInfo.balance）")
        println("流量包条数    ${summary.items.size}")

        // 口径断言（数值会随真实用量漂移，这里只断言「渲染规则」与「字段取到了」）
        // v1.6（PLAN §9）：单位前留一个空格，GB 两位小数去尾零；分钟为整数 + 「 分钟」
        assertTrue(
            "剩余流量显示串不符合 v1.6 口径：${summary.commonBalanceKb.gbText()}",
            Regex("""\d+(\.\d{1,2})? GB""").matches(summary.commonBalanceKb.gbText()),
        )
        assertNotNull("arrear 未取到（balance 与 arrear 都为空）", summary.arrearYuan)
        assertTrue(
            "语音显示串不符合 v1.6 口径：${summary.voiceGeneralBalanceMin.minuteText()}",
            Regex("""\d+ 分钟""").matches(summary.voiceGeneralBalanceMin.minuteText()),
        )
    }
}

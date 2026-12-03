package com.keke.telecomflow.core

import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.ImportDefaults
import com.keke.telecomflow.data.model.RequestConsts
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.OkHttpTelecomApi
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * F5 的唯一判定点：header 值只允许可见 ASCII（0x20..0x7E），空串也算非法。
 *
 * OkHttp 的 `Headers.Builder.add` 对 `<=0x1F`（`\t` 除外）与 `>=0x7F` 抛
 * `IllegalArgumentException`，所以这里的边界就是「会不会在出网前炸」的边界。
 */
class HttpHeaderTest {

    private val fallback = ImportDefaults.USER_AGENT

    @Test
    fun boundaryChars_onlyVisibleAsciiIsValid() {
        // 合法边界：空格 0x20、波浪号 0x7E
        assertTrue("0x20 空格必须合法", HttpHeader.isValidValue(" "))
        assertTrue("0x7E ~ 必须合法", HttpHeader.isValidValue("~"))
        assertTrue(HttpHeader.isValidValue(" a~ "))

        // 非法边界：0x1F / 0x7F 两侧
        assertFalse("0x1F 必须非法", HttpHeader.isValidValue("a\u001Fb"))
        assertFalse("0x7F 必须非法", HttpHeader.isValidValue("a\u007Fb"))
        assertFalse(HttpHeader.isValidValue("\u001F"))
        assertFalse(HttpHeader.isValidValue("\u007F"))
    }

    @Test
    fun controlAndWhitespaceChars_areInvalid() {
        assertFalse("空串非法", HttpHeader.isValidValue(""))
        assertFalse("制表符非法", HttpHeader.isValidValue("a\tb"))
        assertFalse("换行非法", HttpHeader.isValidValue("a\nb"))
        assertFalse("回车非法", HttpHeader.isValidValue("a\rb"))
        assertFalse("NUL 非法", HttpHeader.isValidValue("a\u0000b"))
        assertFalse("纯换行非法", HttpHeader.isValidValue("\n"))
    }

    @Test
    fun nonAscii_isInvalid() {
        assertFalse("中文非法", HttpHeader.isValidValue("P216010901中文"))
        assertFalse("全角空格非法", HttpHeader.isValidValue("\u3000"))
        assertFalse("emoji 非法", HttpHeader.isValidValue("\uD83D\uDE00"))
    }

    @Test
    fun visibleAsciiWithPunctuation_isValid() {
        // 真实 UA 里常见的符号：空格 / % / ( ) / / / ; / . / :
        val samples = listOf(
            "P216010901",
            "Mozilla/5.0 (Linux; Android 14; PEUM00) AppleWebKit/537.36 (KHTML, like Gecko)",
            "Android-14;%E7%94%B5%E4%BF%A1/12.2.0 (Phone 14 Pro)",
            "~!@#\$%^&*()_+-=[]{}|;':,./?<>\"`\\",
        )
        for (sample in samples) {
            assertTrue("应判为合法：$sample", HttpHeader.isValidValue(sample))
        }
    }

    @Test
    fun sanitize_keepsValidValue() {
        val value = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36"
        assertEquals(value, HttpHeader.sanitize(value, fallback))
    }

    @Test
    fun sanitize_replacesInvalidValue() {
        val illegal = listOf(
            "",
            "a\nb",
            "a\tb",
            "a\u0000b",
            "a\u001Fb",
            "a\u007Fb",
            "中文UA",
        )
        for (value in illegal) {
            assertEquals("非法值必须整体回落：$value", fallback, HttpHeader.sanitize(value, fallback))
        }
    }

    /** 兜底值自身必须是合法 header 值，否则「回落」只是把异常从解析期挪回出网期。 */
    @Test
    fun defaultUserAgent_isItselfValid() {
        assertTrue(HttpHeader.isValidValue(ImportDefaults.USER_AGENT))
    }

    // ---- 出网层兜底：旧凭据落盘时可能带非法 UA，query() 不得抛 IllegalArgumentException ----

    private fun credential(userAgent: String): AuthCredential = AuthCredential(
        phone = "13800000000",
        token = "tok-abc",
        provinceCode = "8110000",
        cityCode = "8110100",
        clientType = ImportDefaults.CLIENT_TYPE,
        userAgent = userAgent,
        consts = RequestConsts(
            source = ImportDefaults.SOURCE,
            sourcePassword = ImportDefaults.SOURCE_PASSWORD,
            shopId = ImportDefaults.SHOP_ID,
        ),
        at = Instant.parse("2026-03-01T03:00:00Z"),
        importedAt = Instant.parse("2026-03-01T04:00:00Z"),
        importId = "import-1",
    )

    /**
     * 不发真实请求：拦截器直接返回 200 + `{}`，只为拿到「OkHttp 实际会发出去的 header 值」。
     * 若 sanitize 失效，`Request.Builder().build()` 会在拦截器之前抛 IllegalArgumentException。
     */
    private fun captureUserAgent(rawUserAgent: String): Pair<String?, ApiOutcome> {
        var seen: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                seen = chain.request().header("user-agent")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = OkHttpTelecomApi(client = client)
        val outcome = runBlocking { api.query(credential(rawUserAgent), Instant.parse("2026-03-01T04:05:06Z")) }
        return seen to outcome
    }

    @Test
    fun query_illegalUserAgent_fallsBackInsteadOfThrowing() {
        val (seen, outcome) = captureUserAgent("Mozilla/5.0\nX-Injected: 1")
        assertEquals("非法 UA 必须回落默认值", ImportDefaults.USER_AGENT, seen)
        assertTrue("必须走进网络路径（{} → ParseError），而不是请求构造异常", outcome is ApiOutcome.ParseError)
    }

    @Test
    fun query_legalUserAgent_isSentVerbatim() {
        val ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36"
        val (seen, outcome) = captureUserAgent(ua)
        assertNotNull(seen)
        assertEquals("合法 UA 必须原样发出", ua, seen)
        assertTrue(outcome is ApiOutcome.ParseError)
    }

    @Test
    fun query_illegalUserAgent_neverSurfacesIllegalArgumentException() {
        // 兜底层再兜一层：即使 sanitize 被回退，请求构造也必须被 try 捕获成 HttpError(0, ...)
        val illegal = listOf("", "a\tb", "\u0000", "中文")
        for (ua in illegal) {
            val (seen, outcome) = captureUserAgent(ua)
            assertEquals("非法 UA 必须回落：[$ua]", ImportDefaults.USER_AGENT, seen)
            assertFalse(
                "非法 UA 不得表现为构造异常：[$ua] → $outcome",
                outcome is ApiOutcome.HttpError && outcome.code == 0 &&
                    outcome.message.startsWith("请求构造失败"),
            )
        }
    }

    /** 前提断言：OkHttp 对非法 header 值确实抛 IllegalArgumentException（sanitize 不是摆设）。 */
    @Test
    fun okhttp_rejectsIllegalHeaderValue_outOfTheBox() {
        val thrown = runCatching {
            okhttp3.Request.Builder()
                .url("https://example.com/")
                .header("user-agent", "a\nb")
                .build()
        }.exceptionOrNull()
        assertTrue("OkHttp 必须对非法 header 抛 IllegalArgumentException", thrown is IllegalArgumentException)
    }
}

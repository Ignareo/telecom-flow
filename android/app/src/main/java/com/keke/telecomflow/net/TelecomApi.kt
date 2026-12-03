package com.keke.telecomflow.net

import android.util.Log
import com.keke.telecomflow.cache.RawCache
import com.keke.telecomflow.core.HttpHeader
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.ImportDefaults
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

interface TelecomApi {
    suspend fun query(credential: AuthCredential, now: Instant): ApiOutcome
}

class OkHttpTelecomApi(
    private val client: OkHttpClient = defaultClient(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** debug 原始响应旁路（PLAN §16.1/N6）：只落盘取证，不参与 classify。 */
    private val rawCache: RawCache? = null,
) : TelecomApi {

    override suspend fun query(credential: AuthCredential, now: Instant): ApiOutcome = withContext(io) {
        // 请求构造（含 header 校验与 Request.Builder.build()）整体进 try：OkHttp 对非法 header 值
        // 抛的是 IllegalArgumentException，不在 IOException 覆盖范围内，会冲出 query() 让
        // RefreshCoordinator 的 failStreak / 退避失效。归为 HttpError(0, ...) 让失败计数照常。
        try {
            val payload = AppJson.encodeToString(
                JsonObject.serializer(),
                RequestBuilder.body(credential, now),
            )
            val request = Request.Builder()
                .url(RequestBuilder.ENDPOINT)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .header("user-agent", safeUserAgent(credential.userAgent))
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                // 先落原始响应（debug 才生效），再交给分类器：缓存失败不影响本次结果
                rawCache?.save(body)
                ApiClassifier.classify(response.code, body)
            }
        } catch (e: IllegalArgumentException) {
            ApiOutcome.HttpError(0, "请求构造失败：${e.message}")
        } catch (e: IOException) {
            ApiOutcome.HttpError(0, "网络异常：${e.javaClass.simpleName}")
        }
    }

    /** 落盘旧凭据可能带非法 UA：出网前再回落一次默认值（解析层修不到已存的数据）。 */
    private fun safeUserAgent(raw: String): String {
        val safe = HttpHeader.sanitize(raw, ImportDefaults.USER_AGENT)
        if (safe != raw) {
            Log.w(TAG, "凭据里的 userAgent 含非法字符，已回落默认值")
        }
        return safe
    }

    companion object {
        private const val TAG = "OkHttpTelecomApi"
        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()

        /** 必须用域名访问（SNI），禁止 IP 直连、禁止放宽 hostnameVerifier（PLAN §4.1）。 */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}

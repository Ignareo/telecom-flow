package com.keke.telecomflow.net

import com.keke.telecomflow.cache.RawCache
import com.keke.telecomflow.data.model.AuthCredential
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
        val payload = AppJson.encodeToString(
            JsonObject.serializer(),
            RequestBuilder.body(credential, now),
        )
        val request = Request.Builder()
            .url(RequestBuilder.ENDPOINT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("user-agent", credential.userAgent)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                // 先落原始响应（debug 才生效），再交给分类器：缓存失败不影响本次结果
                rawCache?.save(body)
                ApiClassifier.classify(response.code, body)
            }
        } catch (e: IOException) {
            ApiOutcome.HttpError(0, "网络异常：${e.javaClass.simpleName}")
        }
    }

    companion object {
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

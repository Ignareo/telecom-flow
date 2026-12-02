package com.keke.telecomflow.net

import com.keke.telecomflow.core.CN_ZONE
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 请求构造的唯一出口（施工文档 §4.1）。
 *
 * M0 只落地 `timestamp` 与 `ENDPOINT`：`timestamp` 是 `TimestampTest` 的被测对象，
 * 时区口径（固定 Asia/Shanghai、秒位固定 00）必须在这一阶段钉死。
 * `body()` 需要 `data/model` 的 `AuthCredential`，由 M1 按 §4.1 全文补全，不改本文件的既有签名。
 */
object RequestBuilder {

    const val ENDPOINT: String = "https://appfuwu.189.cn:9021/query/qryImportantData"

    private val TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmm00")

    fun timestamp(now: Instant, zone: ZoneId = CN_ZONE): String =
        TIMESTAMP_FORMAT.format(ZonedDateTime.ofInstant(now, zone))
}

package com.keke.telecomflow.data.serial

import kotlinx.serialization.json.Json

/** 全局 JSON 配置：宽松解析（未知字段忽略）、显式输出 null（N10 需要看到 null 而不是缺键）。 */
val AppJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = false
    encodeDefaults = true
    explicitNulls = true
    prettyPrint = false
    allowSpecialFloatingPointValues = false
}

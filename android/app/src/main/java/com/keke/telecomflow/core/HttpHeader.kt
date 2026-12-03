package com.keke.telecomflow.core

/**
 * HTTP header 值的唯一判定点（PLAN §5.5 / F5）。
 *
 * OkHttp 的 `Headers.Builder.add` 只接受 0x20..0x7E（`\t` 之外的 `<=0x1F` 与 `>=0x7F` 直接抛
 * `IllegalArgumentException`）。导入解析层与出网层必须共用同一判定，否则落盘旧凭据里的非法
 * userAgent 会冲出 `query()`，让 `failStreak` / 退避失效。
 */
object HttpHeader {

    private const val MIN_CHAR_CODE: Int = 0x20
    private const val MAX_CHAR_CODE: Int = 0x7E

    /** 仅当非空、且每个字符都落在可见 ASCII 区间（排除 tab / 换行 / 控制符 / 非 ASCII）才为 true。 */
    fun isValidValue(value: String): Boolean {
        if (value.isEmpty()) return false
        return value.all { it.code in MIN_CHAR_CODE..MAX_CHAR_CODE }
    }

    /** 合法值原样返回；非法值回落 [fallback]（不清洗、不拼接，避免半截 header 值）。 */
    fun sanitize(value: String, fallback: String): String =
        if (isValidValue(value)) value else fallback
}

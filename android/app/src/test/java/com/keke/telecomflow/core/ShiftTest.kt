package com.keke.telecomflow.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PLAN §5.2 手机号凯撒向量：编码 `13800000000` → `35:22222222`（11 字符、8 个 `2`），
 * `delta = -2` 逐字符还原。这是 M0 钉死「账号只在请求体里出现混淆值」的唯一断言点。
 */
class ShiftTest {

    @Test
    fun encode_phone_isCaesarPlusTwo() {
        assertEquals("35:22222222", shift("13800000000", 2))
    }

    @Test
    fun encode_keepsLength_andProducesEightTwos() {
        val encoded = shift("13800000000", 2)
        assertEquals(11, encoded.length)
        assertEquals(8, encoded.count { it == '2' })
    }

    @Test
    fun decode_withMinusTwo_restoresPlainPhone() {
        assertEquals("13800000000", shift(shift("13800000000", 2), -2))
    }

    @Test
    fun encode_otherPhone_roundTripsToo() {
        val phone = "18912345678"
        val encoded = shift(phone, 2)
        assertEquals(phone.length, encoded.length)
        assertEquals(phone, shift(encoded, -2))
    }

    @Test
    fun encode_emptyString_staysEmpty() {
        assertEquals("", shift("", 2))
    }
}

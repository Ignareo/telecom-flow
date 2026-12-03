package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * F1 凭据 blob 结构校验矩阵（PLAN §3.3 / N7 的存储层）。
 *
 * 两段覆盖：
 * 1. [AuthBlobCodec] 纯 JVM 往返与畸形输入（这是历史崩溃点：裸下标访问 + 无长度校验）；
 * 2. `AuthStore.read()` 对损坏 blob 必须**吞掉异常**返回 null 并走 `handleCorruption()`，
 *    不能让 IllegalArgumentException / ClassCastException 穿透到
 *    `ScheduleStateStore.load()` / `RefreshCoordinator`。
 *
 * 说明：这里能真跑 `read()` 是因为加密层不可用（JVM 无 AndroidKeyStore）之前，
 * 结构校验已经先抛异常 —— 正好验证「结构损坏不进入 Cipher」这条顺序。
 */
class AuthStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    private class Fixture(
        val store: AuthStore,
        val dataStore: DataStore<Preferences>,
        val corrupted: AtomicInteger,
    )

    private fun fixture(): Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scopes += scope
        val file = File(folder.root, "auth-${System.nanoTime()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        val corrupted = AtomicInteger(0)
        val store = AuthStore(
            dataStore = dataStore,
            onCorrupted = { corrupted.incrementAndGet() },
        )
        return Fixture(store, dataStore, corrupted)
    }

    @After
    fun tearDown() = runBlocking {
        scopes.forEach { it.coroutineContext[Job]?.cancelAndJoin() }
        scopes.clear()
    }

    /** 把明文 blob 字符串塞进 `credential_cipher`，模拟盘上损坏的密文。 */
    private suspend fun Fixture.putCipher(blob: String) {
        dataStore.edit { it[AuthStore.KEY_CIPHER] = blob }
    }

    // ---------------------------------------------------------------- AuthBlobCodec

    @Test
    fun packUnpack_roundTripsByteExact() {
        val iv = ByteArray(12) { (it + 1).toByte() }
        val ct = ByteArray(32) { (0x40 + it).toByte() }

        val (unpackedIv, unpackedCt) = AuthBlobCodec.unpack(AuthBlobCodec.pack(iv, ct))

        assertArrayEquals("IV 必须逐字节相同", iv, unpackedIv)
        assertArrayEquals("密文必须逐字节相同", ct, unpackedCt)
    }

    @Test
    fun pack_rejectsEmptyIv() {
        assertThrows(IllegalArgumentException::class.java) {
            AuthBlobCodec.pack(ByteArray(0), ByteArray(8))
        }
    }

    @Test
    fun unpack_emptyBlob_throws() {
        assertThrows(IllegalArgumentException::class.java) {
            AuthBlobCodec.unpack(ByteArray(0))
        }
    }

    @Test
    fun unpack_onlyIvSizeByte_throws() {
        // 只有长度前缀、没有 IV：旧实现会在这里抛 ArrayIndexOutOfBoundsException
        assertThrows(IllegalArgumentException::class.java) {
            AuthBlobCodec.unpack(byteArrayOf(4))
        }
    }

    @Test
    fun unpack_ivSizeZero_throws() {
        assertThrows(IllegalArgumentException::class.java) {
            AuthBlobCodec.unpack(byteArrayOf(0, 1, 2, 3, 4, 5))
        }
    }

    @Test
    fun unpack_ivSizeBeyondBuffer_throws() {
        // ivSize=200 但只剩 3 字节：旧实现 copyOfRange 越界（IndexOutOfBoundsException）
        assertThrows(IllegalArgumentException::class.java) {
            AuthBlobCodec.unpack(byteArrayOf(200.toByte(), 1, 2, 3))
        }
    }

    @Test
    fun unpack_emptyCipherText_throws() {
        // ivSize=4 且 IV 占满剩余字节 → 密文为空
        assertThrows(IllegalArgumentException::class.java) {
            AuthBlobCodec.unpack(byteArrayOf(4, 1, 2, 3, 4))
        }
    }

    // ---------------------------------------------------------------- AuthStore.read()

    @Test
    fun read_emptyBlob_returnsNullAndMarksCorruption() = runBlocking {
        val f = fixture()
        f.putCipher("")   // 合法 Base64，但解出来 0 字节

        assertNull(f.store.read())
        assertEquals("结构损坏必须走 handleCorruption()", 1, f.corrupted.get())
    }

    @Test
    fun read_truncatedCipherText_returnsNullAndMarksCorruption() = runBlocking {
        val f = fixture()
        f.putCipher(Base64.getEncoder().encodeToString(byteArrayOf(4, 1, 2, 3, 4)))

        assertNull(f.store.read())
        assertEquals(1, f.corrupted.get())
    }

    @Test
    fun read_illegalBase64_returnsNullAndMarksCorruption() = runBlocking {
        val f = fixture()
        f.putCipher("这不是-base64!!")

        assertNull(f.store.read())
        assertEquals(1, f.corrupted.get())
    }

    @Test
    fun read_typeMismatchedEntry_returnsNullAndClearsKey() = runBlocking {
        val f = fixture()
        // 同名键、不同类型：Preferences.Key 只按 name 判等，篡改 / 旧版本迁移都能造出这一格
        f.dataStore.edit { it[byteArrayPreferencesKey("credential_cipher")] = byteArrayOf(1, 2, 3) }

        assertNull("类型错配必须返回 null 而不是抛 ClassCastException", f.store.read())
        assertEquals("类型错配必须走 handleCorruption()", 1, f.corrupted.get())
        assertFalse(
            "坏类型的数据必须从盘上清除",
            f.dataStore.data.first().contains(AuthStore.KEY_CIPHER),
        )

        // 清理后不再重复触发损坏回调
        assertNull(f.store.read())
        assertEquals(1, f.corrupted.get())
    }

    @Test
    fun read_corruption_removesBadBlobSoNextReadIsClean() = runBlocking {
        val f = fixture()
        f.putCipher(Base64.getEncoder().encodeToString(byteArrayOf(9, 1, 2)))

        assertNull(f.store.read())
        assertEquals(1, f.corrupted.get())

        // 清理生效：坏密文已从盘上移除 → 再读不重复触发损坏回调
        assertNull(f.store.read())
        assertEquals(1, f.corrupted.get())
    }
}

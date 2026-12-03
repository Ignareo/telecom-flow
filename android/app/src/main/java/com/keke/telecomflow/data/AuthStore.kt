package com.keke.telecomflow.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.Base64

/**
 * 密文 blob 的字节层打包/拆包，纯 JVM（不碰 Base64 与 Cipher），供单测覆盖结构矩阵。
 *
 * 盘上格式：`[ivSize: 1 byte][iv: ivSize bytes][cipherText: 剩余字节]`。
 *
 * `unpack` 在进入 Cipher 之前做**全部结构校验**：畸形数据一律抛
 * `IllegalArgumentException`。历史缺陷是裸下标访问（`packed[0]` /
 * `copyOfRange(1, 1+ivSize)`），坏数据会抛
 * `ArrayIndexOutOfBoundsException` / `IndexOutOfBoundsException`，
 * 绕过 `AuthStore.read()` 的损坏分支直接打崩上层。
 */
internal object AuthBlobCodec {

    /** 1 字节长度前缀能表示的最大 IV 长度。 */
    private const val MAX_IV_SIZE = 0xFF

    fun pack(iv: ByteArray, cipherText: ByteArray): ByteArray {
        require(iv.isNotEmpty()) { "IV 不能为空" }
        require(iv.size <= MAX_IV_SIZE) { "IV 长度异常：${iv.size}" }
        val packed = ByteArray(1 + iv.size + cipherText.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(cipherText, 0, packed, 1 + iv.size, cipherText.size)
        return packed
    }

    fun unpack(packed: ByteArray): Pair<ByteArray, ByteArray> {
        require(packed.size >= 2) { "blob 过短：${packed.size}" }
        val ivSize = packed[0].toInt() and 0xFF
        require(ivSize > 0) { "IV 长度非法：$ivSize" }
        val ivEnd = 1 + ivSize
        require(ivEnd <= packed.size) { "IV 越界：ivSize=$ivSize size=${packed.size}" }
        require(ivEnd < packed.size) { "密文为空：size=${packed.size}" }
        return packed.copyOfRange(1, ivEnd) to packed.copyOfRange(ivEnd, packed.size)
    }
}

class AuthStore(
    private val dataStore: DataStore<Preferences>,
    private val onCorrupted: suspend () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : CredentialRepository {

    private val mutex = Mutex()

    /**
     * 读凭据。任何**损坏**都必须在这里被吞掉并转成 `handleCorruption()`，
     * 不允许异常穿透到 `ScheduleStateStore.load()` / `RefreshCoordinator`：
     * 目前覆盖 Keystore 类（AEADBadTag / KeyStore / GeneralSecurity）、反序列化
     * （SerializationException）、密文结构损坏（IllegalArgumentException /
     * IndexOutOfBoundsException，见 [AuthBlobCodec]）与**存储类型错配**
     * （ClassCastException，见 [readBlob]）。
     */
    override suspend fun read(): AuthCredential? = withContext(io) {
        mutex.withLock {
            val blob = readBlob() ?: return@withLock null
            try {
                AppJson.decodeFromString(AuthCredential.serializer(), decrypt(blob))
            } catch (e: SerializationException) {
                // 必须排在 IllegalArgumentException 之前：SerializationException 是它的子类
                Log.w(TAG, "凭据反序列化失败，清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: AEADBadTagException) {
                Log.w(TAG, "Keystore 解密失败（AEADBadTag），清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: KeyStoreException) {
                Log.w(TAG, "Keystore 不可用，清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: GeneralSecurityException) {
                Log.w(TAG, "解密异常，清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: IllegalArgumentException) {
                // 结构损坏（非法 Base64 / blob 过短 / ivSize 越界 / 空密文）：归入凭据损坏，
                // 与 AEADBadTag 同一处置。漏了这条会让坏数据直接打崩 load()/RefreshCoordinator。
                Log.w(TAG, "凭据结构损坏，清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: IndexOutOfBoundsException) {
                // 防御：任何未覆盖的越界下标都按损坏处理，不再向调用方抛
                Log.w(TAG, "凭据字节越界，清凭据并标记重导入", e)
                handleCorruption()
                null
            }
        }
    }

    /**
     * 取盘上的密文 blob；缺失返回 null，**类型错配按损坏处理**后也返回 null。
     *
     * `Preferences.Key` 只按 name 判等，所以同名字段被写成其它类型（人为篡改、旧版本迁移、
     * 未来把字段改成 bytes）时，下标访问会在调用点 checkcast 到 String 抛 `ClassCastException`。
     * 这一行原先在 decrypt 的 try 之外，异常会直接穿透到 `load()` / `RefreshCoordinator`。
     * 这里复用既有 [handleCorruption]（清键 + onCorrupted），不另写一套清理。
     */
    private suspend fun readBlob(): String? = try {
        dataStore.data.first()[KEY_CIPHER]
    } catch (e: CancellationException) {
        throw e   // 协程取消必须上抛（与 handleCorruption() 同一写法）
    } catch (e: ClassCastException) {
        Log.w(TAG, "凭据存储类型错配（同名字段不是 String），清凭据并标记重导入", e)
        handleCorruption()
        null
    }

    override suspend fun write(credential: AuthCredential) {
        withContext(io) {
            mutex.withLock {
                val plain = AppJson.encodeToString(AuthCredential.serializer(), credential)
                val blob = encrypt(plain)
                dataStore.edit { it[KEY_CIPHER] = blob }   // DataStore 内建原子替换（临时文件 + rename）
            }
        }
    }

    override suspend fun clear() {
        withContext(io) {
            mutex.withLock {
                dataStore.edit { it.remove(KEY_CIPHER) }
            }
        }
    }

    private suspend fun handleCorruption() {
        try {
            dataStore.edit { it.remove(KEY_CIPHER) }
        } catch (e: CancellationException) {
            throw e   // 协程取消必须上抛（与 ReceiverJobs/AlarmScheduler 同一写法）
        } catch (e: Exception) {
            Log.w(TAG, "清理损坏凭据失败（继续标记重导入）", e)
        }
        // 清理失败也要标记：坏数据留在盘上不能变成「每次启动都崩」
        onCorrupted()   // 调用方写 needsReimport=true / reimportPrompted=false / failStreak=0 / nextEligibleAt=null
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return BASE64_ENCODER.encodeToString(AuthBlobCodec.pack(cipher.iv, ct))
    }

    /** 结构校验在 [AuthBlobCodec.unpack] 内完成；结构损坏抛 IllegalArgumentException，由 [read] 归类。 */
    private fun decrypt(blob: String): String {
        val (iv, ct) = AuthBlobCodec.unpack(BASE64_DECODER.decode(blob))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    internal companion object {
        const val TAG = "AuthStore"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "telecom_flow_auth"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128

        /**
         * 与旧实现 `android.util.Base64` + `NO_WRAP` 的输出逐字节一致（标准字母表、带 padding、
         * 不换行），存量密文可直接解。换成 JDK 实现是为了**可测**：mockable android.jar 下
         * `android.util.Base64.decode` 返回 null，结构损坏矩阵无法在 JVM 单测里覆盖。
         */
        val BASE64_ENCODER: Base64.Encoder = Base64.getEncoder()
        val BASE64_DECODER: Base64.Decoder = Base64.getDecoder()
        val KEY_CIPHER = stringPreferencesKey("credential_cipher")
    }
}

package com.keke.telecomflow.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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

class AuthStore(
    private val dataStore: DataStore<Preferences>,
    private val onCorrupted: suspend () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : CredentialRepository {

    private val mutex = Mutex()

    override suspend fun read(): AuthCredential? = withContext(io) {
        mutex.withLock {
            val blob = dataStore.data.first()[KEY_CIPHER] ?: return@withLock null
            try {
                AppJson.decodeFromString(AuthCredential.serializer(), decrypt(blob))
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
            } catch (e: SerializationException) {
                Log.w(TAG, "凭据反序列化失败，清凭据并标记重导入", e)
                handleCorruption()
                null
            }
        }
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
        val iv = cipher.iv
        require(iv.size < 256) { "IV 长度异常" }
        val packed = ByteArray(1 + iv.size + ct.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(ct, 0, packed, 1 + iv.size, ct.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val packed = Base64.decode(blob, Base64.NO_WRAP)
        val ivSize = packed[0].toInt() and 0xFF
        val iv = packed.copyOfRange(1, 1 + ivSize)
        val ct = packed.copyOfRange(1 + ivSize, packed.size)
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

    private companion object {
        const val TAG = "AuthStore"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "telecom_flow_auth"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        val KEY_CIPHER = stringPreferencesKey("credential_cipher")
    }
}

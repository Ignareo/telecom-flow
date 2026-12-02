package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.AuthCredential

interface CredentialRepository {
    /** 读取凭据；解密失败时清凭据、标记需重导入，返回 null。 */
    suspend fun read(): AuthCredential?

    suspend fun write(credential: AuthCredential)

    suspend fun clear()
}

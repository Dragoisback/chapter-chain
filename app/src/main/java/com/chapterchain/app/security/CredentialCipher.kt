package com.chapterchain.app.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.chapterchain.app.domain.Credentials
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SealedCredentials(val email: ByteArray, val password: ByteArray, val iv: ByteArray)

/**
 * Encrypts account credentials with an AES-256-GCM key that never leaves the Android Keystore.
 * The profile name and field name are bound in as associated data, so ciphertext cannot be moved
 * from one account or column to another.
 */
class CredentialCipher {

    fun seal(profileName: String, credentials: Credentials): SealedCredentials {
        val key = key()
        val email = AesGcmCodec.encrypt(key, credentials.email.toByteArray(Charsets.UTF_8), aad(profileName, EMAIL))
        val password = AesGcmCodec.encrypt(
            key,
            credentials.password.toByteArray(Charsets.UTF_8),
            aad(profileName, PASSWORD),
        )
        return SealedCredentials(email.cipherText, password.cipherText, AesGcmCodec.packIvs(email.iv, password.iv))
    }

    /** Throws if the key is gone or the stored data has been altered. */
    fun open(profileName: String, sealed: SealedCredentials): Credentials {
        val key = key()
        val (emailIv, passwordIv) = AesGcmCodec.unpackIvs(sealed.iv)
        val email = AesGcmCodec.decrypt(key, emailIv, sealed.email, aad(profileName, EMAIL))
        val password = AesGcmCodec.decrypt(key, passwordIv, sealed.password, aad(profileName, PASSWORD))
        return Credentials(String(email, Charsets.UTF_8), String(password, Charsets.UTF_8))
    }

    private fun aad(profileName: String, field: String) = "$profileName|$field".toByteArray(Charsets.UTF_8)

    // Synchronized so two first-time callers cannot each generate a key and overwrite one another.
    @Synchronized
    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "chapterchain_credentials_v1"
        const val EMAIL = "email"
        const val PASSWORD = "password"
    }
}

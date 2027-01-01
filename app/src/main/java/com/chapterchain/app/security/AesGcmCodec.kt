package com.chapterchain.app.security

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM over a key supplied by the caller (on the device, an Android Keystore key).
 *
 * The cipher always chooses the IV. An account has two encrypted fields under one key, and GCM must
 * never reuse an IV, so the account's single IV column holds two of them back to back.
 */
object AesGcmCodec {
    const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    class Sealed(val iv: ByteArray, val cipherText: ByteArray)

    fun encrypt(key: SecretKey, plain: ByteArray, aad: ByteArray): Sealed {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad)
        val cipherText = cipher.doFinal(plain)
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Unexpected IV length ${iv.size}" }
        return Sealed(iv, cipherText)
    }

    /** Throws if the data, the IV, the key or [aad] is not what was used to encrypt. */
    fun decrypt(key: SecretKey, iv: ByteArray, cipherText: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(cipherText)
    }

    fun packIvs(first: ByteArray, second: ByteArray): ByteArray {
        require(first.size == IV_BYTES && second.size == IV_BYTES)
        return first + second
    }

    fun unpackIvs(packed: ByteArray): Pair<ByteArray, ByteArray> {
        require(packed.size == IV_BYTES * 2) { "Stored IV has length ${packed.size}" }
        return packed.copyOfRange(0, IV_BYTES) to packed.copyOfRange(IV_BYTES, IV_BYTES * 2)
    }
}

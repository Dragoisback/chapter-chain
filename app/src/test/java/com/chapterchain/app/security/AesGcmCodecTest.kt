package com.chapterchain.app.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.KeyGenerator

class AesGcmCodecTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val aad = "acct-1|password".toByteArray()

    @Test
    fun roundTripsAndUsesAFreshIvEveryTime() {
        val plain = "pässword with spaces".toByteArray()
        val first = AesGcmCodec.encrypt(key, plain, aad)
        val second = AesGcmCodec.encrypt(key, plain, aad)
        assertFalse(first.iv.contentEquals(second.iv))
        assertFalse(first.cipherText.contentEquals(second.cipherText))
        assertArrayEquals(plain, AesGcmCodec.decrypt(key, first.iv, first.cipherText, aad))
    }

    @Test
    fun refusesTamperedOrSwappedData() {
        val sealed = AesGcmCodec.encrypt(key, "x".toByteArray(), aad)
        assertThrows(Exception::class.java) {
            AesGcmCodec.decrypt(key, sealed.iv, sealed.cipherText, "acct-2|password".toByteArray())
        }
        sealed.cipherText[0] = (sealed.cipherText[0].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) {
            AesGcmCodec.decrypt(key, sealed.iv, sealed.cipherText, aad)
        }
    }

    @Test
    fun packsTwoIvsIntoOneColumn() {
        val a = ByteArray(12) { it.toByte() }
        val b = ByteArray(12) { (it + 40).toByte() }
        val (first, second) = AesGcmCodec.unpackIvs(AesGcmCodec.packIvs(a, b))
        assertArrayEquals(a, first)
        assertArrayEquals(b, second)
        assertThrows(IllegalArgumentException::class.java) { AesGcmCodec.unpackIvs(ByteArray(12)) }
    }
}

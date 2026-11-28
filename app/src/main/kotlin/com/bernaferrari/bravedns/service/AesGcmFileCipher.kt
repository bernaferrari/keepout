/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.service

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Authenticated file encryption bound to the destination basename. */
internal class AesGcmFileCipher(private val keyProvider: () -> SecretKey) {
    fun encrypt(plaintext: ByteArray, associatedName: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        val iv = requireNotNull(cipher.iv)
        if (iv.size !in MIN_IV_SIZE..MAX_IV_SIZE) {
            throw GeneralSecurityException("Invalid generated GCM IV length")
        }
        cipher.updateAAD(associatedName.toByteArray(StandardCharsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)
        val envelope = ByteArray(HEADER_SIZE + iv.size + ciphertext.size)
        MAGIC.copyInto(envelope)
        envelope[4] = VERSION
        envelope[5] = iv.size.toByte()
        iv.copyInto(envelope, HEADER_SIZE)
        ciphertext.copyInto(envelope, HEADER_SIZE + iv.size)
        return envelope
    }

    @Suppress("ThrowsCount") // Each malformed-envelope invariant is rejected explicitly before decryption.
    fun decrypt(envelope: ByteArray, associatedName: String): ByteArray {
        if (envelope.size < HEADER_SIZE + MIN_IV_SIZE + GCM_TAG_BYTES) {
            throw GeneralSecurityException("Encrypted file is truncated")
        }
        if (!envelope.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw GeneralSecurityException("Encrypted file has wrong magic")
        }
        if (envelope[4] != VERSION) {
            throw GeneralSecurityException("Unsupported encrypted file version")
        }
        val ivLength = envelope[5].toInt() and 0xff
        if (ivLength !in MIN_IV_SIZE..MAX_IV_SIZE) {
            throw GeneralSecurityException("Invalid GCM IV length")
        }
        if (envelope.size < HEADER_SIZE + ivLength + GCM_TAG_BYTES) {
            throw GeneralSecurityException("Encrypted file is truncated")
        }
        val iv = envelope.copyOfRange(HEADER_SIZE, HEADER_SIZE + ivLength)
        val ciphertext = envelope.copyOfRange(HEADER_SIZE + ivLength, envelope.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(associatedName.toByteArray(StandardCharsets.UTF_8))
        return cipher.doFinal(ciphertext)
    }

    fun openEncryptingOutputStream(file: File): OutputStream {
        return object : OutputStream() {
            private val plaintext = ByteArrayOutputStream()
            private var closed = false

            override fun write(value: Int) {
                ensureOpen()
                plaintext.write(value)
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                ensureOpen()
                plaintext.write(bytes, offset, length)
            }

            override fun close() {
                if (closed) return
                closed = true
                val envelope = encrypt(plaintext.toByteArray(), file.name)
                FileOutputStream(file).use { it.write(envelope) }
            }

            private fun ensureOpen() {
                if (closed) throw IOException("Encrypted output stream is closed")
            }
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val HEADER_SIZE = 6
        const val VERSION: Byte = 1
        const val MIN_IV_SIZE = 12
        const val MAX_IV_SIZE = 16
        const val GCM_TAG_BYTES = 16
        const val GCM_TAG_BITS = 128
        val MAGIC = byteArrayOf('K'.code.toByte(), 'O'.code.toByte(), 'E'.code.toByte(), 'F'.code.toByte())
    }
}

internal object AndroidKeyStoreKeyProvider {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "keepout_encrypted_file_master_key_v1"

    @Synchronized
    fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}

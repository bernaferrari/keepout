/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.service

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AesGcmFileCipherTest {
    @get:Rule val temporary = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmFileCipher { key }

    @Test
    fun roundTripsTextBinaryAndEmptyPayloads() {
        val payloads = listOf(
            "hello encrypted world".toByteArray(StandardCharsets.UTF_8),
            byteArrayOf(0, 1, 2, -1, -128, 127, 42),
            byteArrayOf(),
        )
        payloads.forEach { plaintext ->
            val envelope = cipher.encrypt(plaintext, "payload.bin")
            assertArrayEquals(plaintext, cipher.decrypt(envelope, "payload.bin"))
        }
    }

    @Test
    fun repeatedEncryptionUsesFreshIvAndCiphertext() {
        val plaintext = "same plaintext".toByteArray(StandardCharsets.UTF_8)
        val first = cipher.encrypt(plaintext, "payload.bin")
        val second = cipher.encrypt(plaintext, "payload.bin")

        assertFalse(iv(first).contentEquals(iv(second)))
        assertFalse(ciphertext(first).contentEquals(ciphertext(second)))
    }

    @Test
    fun tamperingWithCiphertextIvHeaderOrTagIsRejected() {
        val envelope = cipher.encrypt("authenticated".toByteArray(), "payload.bin")
        val ivStart = 6
        val ciphertextStart = ivStart + ivLength(envelope)
        val tamperPositions = listOf(3, ivStart, ciphertextStart + 1, envelope.lastIndex)

        tamperPositions.forEach { position ->
            val tampered = envelope.copyOf()
            tampered[position] = (tampered[position] + 1).toByte()
            assertThrows(GeneralSecurityException::class.java) {
                cipher.decrypt(tampered, "payload.bin")
            }
        }
    }

    @Test
    fun wrongAssociatedFilenameIsRejected() {
        val envelope = cipher.encrypt("bound".toByteArray(), "identity_prod.json")
        assertThrows(GeneralSecurityException::class.java) {
            cipher.decrypt(envelope, "identity_test.json")
        }
    }

    @Test
    fun malformedEnvelopeIsRejected() {
        val envelope = cipher.encrypt("payload".toByteArray(), "payload.bin")

        assertThrows(GeneralSecurityException::class.java) {
            cipher.decrypt(envelope.copyOf(envelope.size - 1), "payload.bin")
        }
        val wrongMagic = envelope.copyOf()
        wrongMagic[0] = 'X'.code.toByte()
        assertThrows(GeneralSecurityException::class.java) {
            cipher.decrypt(wrongMagic, "payload.bin")
        }
        val wrongVersion = envelope.copyOf()
        wrongVersion[4] = 2
        assertThrows(GeneralSecurityException::class.java) {
            cipher.decrypt(wrongVersion, "payload.bin")
        }
    }

    @Test
    fun atomicWriterReplacementProducesReadableEnvelopeUnderDestinationBasename() {
        val target = File(temporary.root, "identity.json")
        val staging = File(temporary.root, "staging")
        fun writer(replace: (File, File) -> Unit) = AtomicEncryptedFileWriter(
            stagingRoot = staging,
            openEncrypted = { cipher.openEncryptingOutputStream(it) },
            sync = {},
            replace = replace,
        )
        fun move(from: File, to: File) {
            Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }

        writer(::move).write(target, "old".toByteArray())
        var oldVisibleAtCommit = false
        writer { from, to ->
            oldVisibleAtCommit = cipher.decrypt(to.readBytes(), to.name).contentEquals("old".toByteArray())
            move(from, to)
        }.write(target, "replacement".toByteArray())

        assertTrue(oldVisibleAtCommit)
        assertArrayEquals("replacement".toByteArray(), cipher.decrypt(target.readBytes(), target.name))
        assertFalse(String(target.readBytes()).contains("replacement"))
        assertTrue(requireNotNull(staging.list()).isEmpty())
    }

    private fun ivLength(envelope: ByteArray) = envelope[5].toInt() and 0xff
    private fun iv(envelope: ByteArray) = envelope.copyOfRange(6, 6 + ivLength(envelope))
    private fun ciphertext(envelope: ByteArray) = envelope.copyOfRange(6 + ivLength(envelope), envelope.size)
}

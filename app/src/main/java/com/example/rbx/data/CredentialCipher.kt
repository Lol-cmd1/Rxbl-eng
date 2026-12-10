package com.example.rbx.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface CredentialKeyProvider {
    fun getOrCreateSecretKey(): SecretKey
}

class AndroidKeyStoreKeyProvider(
    private val alias: String = DEFAULT_ALIAS
) : CredentialKeyProvider {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_ALIAS = "bloxforge_credentials_aes256"
    }

    @Synchronized
    override fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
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

class CredentialCipher(
    private val keyProvider: CredentialKeyProvider = AndroidKeyStoreKeyProvider()
) {
    companion object {
        private const val PREFIX = "enc:v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val EXPECTED_IV_BYTES = 12
    }

    fun isEncrypted(stored: String?): Boolean =
        stored != null && stored.startsWith(PREFIX)

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return ""
        val key = keyProvider.getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return "$PREFIX${encodeBase64(iv)}:${encodeBase64(ciphertext)}"
    }

    fun decrypt(stored: String?): String {
        if (stored.isNullOrBlank()) return ""
        if (!isEncrypted(stored)) return stored
        return runCatching {
            val payload = stored.removePrefix(PREFIX)
            val sepIdx = payload.indexOf(':')
            if (sepIdx <= 0 || sepIdx >= payload.length - 1) return ""
            val iv = decodeBase64(payload.substring(0, sepIdx)) ?: return ""
            if (iv.size != EXPECTED_IV_BYTES) return ""
            val ciphertext = decodeBase64(payload.substring(sepIdx + 1)) ?: return ""
            if (ciphertext.isEmpty()) return ""
            val key = keyProvider.getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    private fun encodeBase64(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
            out.append(alphabet[b0 ushr 2])
            out.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            out.append(if (hasB1) alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            out.append(if (hasB2) alphabet[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    private fun decodeBase64(input: String): ByteArray? {
        if (input.isEmpty() || input.length % 4 != 0) return null
        val out = ByteArray((input.length / 4) * 3)
        var outLen = 0
        var i = 0
        while (i < input.length) {
            val c0 = base64Val(input[i])
            val c1 = base64Val(input[i + 1])
            val ch2 = input[i + 2]
            val ch3 = input[i + 3]
            val c2 = if (ch2 == '=') -2 else base64Val(ch2)
            val c3 = if (ch3 == '=') -2 else base64Val(ch3)
            if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) return null
            if (c2 == -2 && c3 != -2) return null

            out[outLen++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            if (c2 >= 0) {
                out[outLen++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            }
            if (c3 >= 0) {
                out[outLen++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
            i += 4
        }
        return out.copyOf(outLen)
    }

    private fun base64Val(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }
}

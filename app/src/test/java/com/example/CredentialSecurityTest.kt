package com.example

import com.example.rbx.data.CredentialCipher
import com.example.rbx.data.CredentialKeyProvider
import com.example.rbx.data.EngineSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class CredentialSecurityTest {

    private class TestKeyProvider : CredentialKeyProvider {
        private val key: SecretKey by lazy {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
        override fun getOrCreateSecretKey(): SecretKey = key
    }

    private fun resolveResXml(relativePath: String): File {
        val candidates = listOf(
            File("src/main/res/xml/$relativePath"),
            File("app/src/main/res/xml/$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find $relativePath in ${candidates.map { it.absolutePath }}")
    }

    @Test
    fun `credential cipher encrypts with random iv and round trips aes gcm`() {
        val cipher = CredentialCipher(TestKeyProvider())
        val cookie = "_|WARNING:-DO-NOT-SHARE-THIS.--Sharing-this-will-allow-someone-to-log-in-as-you|_"
        val apiKey = "opencloud-secret-key-998877"

        val enc1 = cipher.encrypt(cookie)
        val enc2 = cipher.encrypt(cookie)
        assertTrue(cipher.isEncrypted(enc1))
        assertTrue(cipher.isEncrypted(enc2))
        assertNotEquals("Each encryption must use a distinct IV", enc1, enc2)
        assertFalse("Ciphertext must not contain plaintext cookie", enc1.contains("DO-NOT-SHARE"))
        assertEquals(cookie, cipher.decrypt(enc1))
        assertEquals(cookie, cipher.decrypt(enc2))

        val encKey = cipher.encrypt(apiKey)
        assertTrue(cipher.isEncrypted(encKey))
        assertFalse(encKey.contains("opencloud-secret"))
        assertEquals(apiKey, cipher.decrypt(encKey))
    }

    @Test
    fun `credential cipher handles blanks legacy plaintext and tampered payloads safely`() {
        val cipher = CredentialCipher(TestKeyProvider())
        assertEquals("", cipher.encrypt(""))
        assertEquals("", cipher.encrypt("   "))
        assertEquals("", cipher.decrypt(null))
        assertEquals("", cipher.decrypt(""))

        // Legacy plaintext is readable until migrated and marked unencrypted
        val legacy = "legacy-plain-cookie"
        assertFalse(cipher.isEncrypted(legacy))
        assertEquals(legacy, cipher.decrypt(legacy))

        // Tampered or truncated encrypted payload must fail closed (empty string), never leak ciphertext
        val encrypted = cipher.encrypt("secret-value")
        val tampered = encrypted.dropLast(4) + "AAAA"
        assertEquals("", cipher.decrypt(tampered))
        assertEquals("", cipher.decrypt("enc:v1:invalid-payload"))

        // Wrong key must also fail closed
        val otherCipher = CredentialCipher(TestKeyProvider())
        assertEquals("", otherCipher.decrypt(encrypted))
    }

    @Test
    fun `engine settings toString redacts cookie and open cloud api key`() {
        val settings = EngineSettings(
            playerDisplayName = "BuilderOne",
            robloxCookie = "super-secret-roblosecurity-token",
            openCloudApiKey = "oc-live-secret-api-key",
            openCloudUniverseId = "123456789"
        )
        val rendered = settings.toString()
        assertFalse(rendered.contains("super-secret-roblosecurity-token"))
        assertFalse(rendered.contains("oc-live-secret-api-key"))
        assertTrue(rendered.contains("[REDACTED]"))
        assertTrue(rendered.contains("BuilderOne"))
    }

    @Test
    fun `backup and data extraction rules exclude datastore and sharedpref secrets`() {
        val backupRules = resolveResXml("backup_rules.xml").readText()
        assertTrue(backupRules.contains("<exclude"))
        assertTrue(backupRules.contains("datastore/bloxforge_prefs.preferences_pb"))
        assertTrue(backupRules.contains("domain=\"sharedpref\""))

        val extractionRules = resolveResXml("data_extraction_rules.xml").readText()
        assertTrue(extractionRules.contains("<cloud-backup>"))
        assertTrue(extractionRules.contains("<device-transfer>"))
        assertTrue(extractionRules.contains("datastore/bloxforge_prefs.preferences_pb"))
        assertTrue(extractionRules.contains("domain=\"sharedpref\""))
    }
}

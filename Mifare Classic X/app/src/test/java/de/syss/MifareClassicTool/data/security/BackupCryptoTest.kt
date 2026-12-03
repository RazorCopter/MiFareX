package de.syss.MifareClassicTool.data.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {

    @Test
    fun encryptAndDecryptRoundTrip() {
        val plaintext = """{"version":1,"vendors":[{"id":"v1","name":"Test"}]}"""
        val encrypted = BackupCrypto.encrypt(plaintext, "S3cr3t!Pass")

        assertTrue(BackupCrypto.isEncryptedPayload(encrypted))
        assertFalse(encrypted.contains("Test"))

        val decrypted = BackupCrypto.decrypt(encrypted, "S3cr3t!Pass")
        assertEquals(plaintext, decrypted)
    }

    @Test
    fun uniqueSaltAndIvProduceDifferentCiphertexts() {
        val plaintext = """{"version":1,"vendors":[]}"""
        val first = BackupCrypto.encrypt(plaintext, "same-password")
        val second = BackupCrypto.encrypt(plaintext, "same-password")
        assertNotEquals(first, second)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decryptFailsWithWrongPassphrase() {
        val encrypted = BackupCrypto.encrypt("secret-payload", "correct-password")
        BackupCrypto.decrypt(encrypted, "wrong-password")
    }

    @Test
    fun detectsPlaintextVsEncrypted() {
        assertFalse(BackupCrypto.isEncryptedPayload("""{"version":1,"vendors":[]}"""))
        assertFalse(BackupCrypto.isEncryptedPayload("not json"))
    }
}

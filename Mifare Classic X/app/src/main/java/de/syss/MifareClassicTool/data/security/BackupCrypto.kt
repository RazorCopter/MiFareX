package de.syss.MifareClassicTool.data.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
private data class EncryptedBackupEnvelope(
    val mctxEncrypted: Int = 1,
    val iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    val salt: String,
    val iv: String,
    val ciphertext: String
)

/**
 * Authenticated encryption (AES-256-GCM + PBKDF2WithHmacSHA256) for VendorExportBundle backups.
 */
object BackupCrypto {
    internal const val DEFAULT_ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun isEncryptedPayload(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.startsWith("{") && trimmed.contains("\"mctxEncrypted\"")
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun encrypt(plaintext: String, passphrase: String): String {
        require(passphrase.isNotEmpty()) { "La password non può essere vuota." }

        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }

        val key = deriveKey(passphrase, salt, DEFAULT_ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val encryptedBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

        val envelope = EncryptedBackupEnvelope(
            iterations = DEFAULT_ITERATIONS,
            salt = Base64.encode(salt),
            iv = Base64.encode(iv),
            ciphertext = Base64.encode(encryptedBytes)
        )
        return json.encodeToString(envelope)
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun decrypt(rawEnvelope: String, passphrase: String): String {
        require(passphrase.isNotEmpty()) { "Inserisci la password per decifrare il backup." }

        val envelope = json.decodeFromString<EncryptedBackupEnvelope>(rawEnvelope)
        require(envelope.mctxEncrypted == 1) { "Versione cifratura non supportata: ${envelope.mctxEncrypted}" }
        require(envelope.iterations in 10_000..1_000_000) { "Parametri di derivazione chiave non validi." }

        val salt = Base64.decode(envelope.salt)
        val iv = Base64.decode(envelope.iv)
        val ciphertext = Base64.decode(envelope.ciphertext)

        val key = deriveKey(passphrase, salt, envelope.iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val decrypted = try {
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            throw IllegalArgumentException("Password errata o file di backup corrotto.")
        }
        return String(decrypted, Charsets.UTF_8)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val encoded = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(encoded, "AES")
    }
}

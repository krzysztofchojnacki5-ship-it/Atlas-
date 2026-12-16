package pl.atlas.app

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Reader for AiMaster's password-protected AIMASTER_BACKUP v1 envelope. */
object AtlasBackupCrypto {
    private const val ITERATIONS = 210_000
    private const val MAX_PLAIN_BYTES = 4 * 1024 * 1024
    private const val MAX_ENVELOPE_CHARS = 6 * 1024 * 1024

    private fun deriveKey(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        return try {
            val encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            try { SecretKeySpec(encoded, "AES") } finally { encoded.fill(0) }
        } finally { spec.clearPassword() }
    }

    fun isAiMasterEnvelope(encoded: String): Boolean {
        if (encoded.length > MAX_ENVELOPE_CHARS) return false
        return runCatching { JSONObject(encoded).optString("format") == "AIMASTER_BACKUP" }.getOrDefault(false)
    }

    fun decrypt(encoded: String, password: CharArray): String {
        require(password.size >= 8) { "Hasło musi mieć co najmniej 8 znaków." }
        require(encoded.length <= MAX_ENVELOPE_CHARS) { "Plik kopii przekracza limit 6 MiB." }
        val envelope = runCatching { JSONObject(encoded) }
            .getOrElse { throw IllegalArgumentException("Nieprawidłowy format pliku kopii AiMaster.") }
        require(envelope.optString("format") == "AIMASTER_BACKUP" && envelope.optInt("version", -1) == 1) {
            "Nieobsługiwany format lub wersja kopii AiMaster."
        }
        require(envelope.optInt("iterations", ITERATIONS) == ITERATIONS) {
            "Nieobsługiwana konfiguracja szyfrowania kopii."
        }

        var salt: ByteArray? = null
        var iv: ByteArray? = null
        var ciphertext: ByteArray? = null
        return try {
            salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
            iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
            ciphertext = Base64.decode(envelope.getString("data"), Base64.NO_WRAP)
            require(salt.size == 16 && iv.size == 12) { "Uszkodzone parametry szyfrowania kopii." }
            require(ciphertext.size in 17..(MAX_PLAIN_BYTES + 16)) { "Dane kopii mają nieprawidłowy rozmiar." }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(128, iv))
            val plain = try {
                cipher.doFinal(ciphertext)
            } catch (_: AEADBadTagException) {
                throw IllegalArgumentException("Nieprawidłowe hasło lub uszkodzony plik kopii.")
            }
            try {
                require(plain.size <= MAX_PLAIN_BYTES) { "Odszyfrowana baza przekracza limit 4 MB." }
                String(plain, Charsets.UTF_8)
            } finally { plain.fill(0) }
        } finally {
            salt?.fill(0)
            iv?.fill(0)
            ciphertext?.fill(0)
        }
    }
}

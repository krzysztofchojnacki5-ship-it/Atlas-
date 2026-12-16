package pl.atlas.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** API credentials are encrypted with an AES-GCM key held by Android Keystore. */
class SecureKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences("atlas_secrets", Context.MODE_PRIVATE)
    private val alias = "atlas_provider_key_v1"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        check(!prefs.all.keys.any { it.endsWith("_ciphertext") }) {
            "Brak klucza szyfrującego dla zapisanych danych. Nie nadpisano istniejącego sekretu."
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return gen.generateKey()
    }

    private fun encryptValue(value: String): String {
        require(value.isNotBlank() && value.length <= 8192)
        val bytes = value.trim().toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val encrypted = cipher.doFinal(bytes)
            val packed = cipher.iv + encrypted
            try { Base64.encodeToString(packed, Base64.NO_WRAP) }
            finally { packed.fill(0); encrypted.fill(0) }
        } finally { bytes.fill(0) }
    }

    @Synchronized fun save(provider: String, value: String): Boolean {
        if (!provider.matches(Regex("[A-Za-z0-9._:-]{1,128}")) || value.isBlank()) return false
        return runCatching {
            prefs.edit().putString("${provider}_ciphertext", encryptValue(value)).commit()
        }.getOrDefault(false)
    }

    /** Encrypts every imported provider key first, then commits the whole batch atomically. */
    @Synchronized fun saveAll(values: Map<String, String>): Boolean {
        if (values.isEmpty() || values.size > 500) return false
        if (values.keys.any { !it.matches(Regex("[A-Za-z0-9._:-]{1,128}")) }) return false
        return runCatching {
            val encrypted = values.mapValues { (_, value) -> encryptValue(value) }
            val editor = prefs.edit()
            encrypted.forEach { (provider, ciphertext) ->
                editor.putString("${provider}_ciphertext", ciphertext)
            }
            editor.commit()
        }.getOrDefault(false)
    }

    @Synchronized fun read(provider: String): String? {
        val packed = prefs.getString("${provider}_ciphertext", null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        return try {
            require(packed.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed.copyOfRange(0,12)))
            String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
        } finally { packed.fill(0) }
    }

    fun clear(provider: String): Boolean = prefs.edit().remove("${provider}_ciphertext").commit()
}

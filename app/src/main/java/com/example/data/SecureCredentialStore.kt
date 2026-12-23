package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface CredentialStore {
    fun load(): SavedCredentials
    fun save(serverUrl: String, apiToken: String)
    fun clear()
}

/**
 * Android Keystore-backed AES-256-GCM credential store.
 *
 * Encrypts the API Bearer token with a non-exportable symmetric key in AndroidKeyStore
 * using a fresh random 12-byte IV per write. Falls back safely by clearing corrupt
 * entries if the keystore key is invalidated (e.g., lock-screen reset).
 */
class KeystoreCredentialStore(context: Context) : CredentialStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): SavedCredentials {
        val url = prefs.getString(KEY_SERVER_URL, "") ?: ""
        val encoded = prefs.getString(KEY_ENCRYPTED_TOKEN, null) ?: return SavedCredentials(url, "")
        return runCatching {
            val decrypted = decrypt(encoded)
            SavedCredentials(serverUrl = url, apiToken = decrypted)
        }.getOrElse {
            // Wipe unreadable ciphertext instead of exposing or crashing
            prefs.edit().remove(KEY_ENCRYPTED_TOKEN).apply()
            SavedCredentials(serverUrl = url, apiToken = "")
        }
    }

    override fun save(serverUrl: String, apiToken: String) {
        val cleanUrl = serverUrl.trim()
        val cleanToken = apiToken.trim()
        val editor = prefs.edit().putString(KEY_SERVER_URL, cleanUrl)
        if (cleanToken.isEmpty()) {
            editor.remove(KEY_ENCRYPTED_TOKEN)
        } else {
            val encrypted = encrypt(cleanToken)
            editor.putString(KEY_ENCRYPTED_TOKEN, encrypted)
        }
        // Remove any legacy plaintext token from previous app versions
        editor.remove(LEGACY_PLAINTEXT_TOKEN_KEY)
        editor.apply()
    }

    override fun clear() {
        prefs.edit()
            .remove(KEY_SERVER_URL)
            .remove(KEY_ENCRYPTED_TOKEN)
            .remove(LEGACY_PLAINTEXT_TOKEN_KEY)
            .apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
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

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > 2) { "Encrypted payload too short." }
        val ivLen = combined[0].toInt() and 0xFF
        require(ivLen in 12..16 && combined.size > 1 + ivLen) { "Invalid IV metadata." }
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plaintext = cipher.doFinal(ciphertext)
        return String(plaintext, Charsets.UTF_8)
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "novartis_ml_api_token_aes_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "novartis_secure_creds"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_ENCRYPTED_TOKEN = "api_token_enc_gcm"
        private const val LEGACY_PLAINTEXT_TOKEN_KEY = "api_token"
    }
}

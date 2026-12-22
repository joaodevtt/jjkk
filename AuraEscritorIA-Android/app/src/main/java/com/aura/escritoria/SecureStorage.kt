package com.aura.escritoria

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Armazena a chave de API localmente usando criptografia AES-256-GCM
 * protegida pelo Android Keystore do proprio aparelho.
 */
class SecureStorage(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "aura_secure_prefs"
        private const val KEY_ALIAS = "aura_nvidia_api_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val PREF_API_KEY_ENC = "api_key_enc"
        private const val PREF_API_KEY_IV = "api_key_iv"
        private const val PREF_BASE_URL = "base_url"
        private const val PREF_MODEL_ID = "model_id"

        const val DEFAULT_BASE_URL = "https://integrate.api.nvidia.com/v1"
        const val DEFAULT_MODEL_ID = "meta/llama-3.1-8b-instruct"
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null)
        if (existing is KeyStore.SecretKeyEntry) {
            return existing.secretKey
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun saveApiKey(plainKey: String) {
        val trimmed = plainKey.trim()
        if (trimmed.isEmpty()) {
            clearApiKey()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        prefs.edit()
            .putString(PREF_API_KEY_ENC, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(PREF_API_KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .apply()
    }

    fun getApiKey(): String? {
        val encB64 = prefs.getString(PREF_API_KEY_ENC, null) ?: return null
        val ivB64 = prefs.getString(PREF_API_KEY_IV, null) ?: return null
        return try {
            val enc = Base64.decode(encB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun hasApiKey(): Boolean = !getApiKey().isNullOrBlank()

    fun getMaskedApiKey(): String {
        val key = getApiKey() ?: return ""
        if (key.length <= 10) return "••••••••"
        return "${key.take(6)}••••••${key.takeLast(4)}"
    }

    fun clearApiKey() {
        prefs.edit()
            .remove(PREF_API_KEY_ENC)
            .remove(PREF_API_KEY_IV)
            .apply()
    }

    fun saveBaseUrl(url: String) {
        val clean = url.trim().ifEmpty { DEFAULT_BASE_URL }
        prefs.edit().putString(PREF_BASE_URL, clean).apply()
    }

    fun getBaseUrl(): String = prefs.getString(PREF_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL

    fun saveModelId(model: String) {
        val clean = model.trim().ifEmpty { DEFAULT_MODEL_ID }
        prefs.edit().putString(PREF_MODEL_ID, clean).apply()
    }

    fun getModelId(): String = prefs.getString(PREF_MODEL_ID, DEFAULT_MODEL_ID) ?: DEFAULT_MODEL_ID
}

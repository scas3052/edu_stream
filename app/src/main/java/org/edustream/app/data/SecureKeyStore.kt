package org.edustream.app.data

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
 * Stores the student's API key encrypted with an AES-256-GCM key that lives in the Android Keystore
 * (hardware-backed where available). The plain key never touches disk; it is kept in memory while the app runs.
 */
class SecureKeyStore(
    context: Context,
    prefsName: String = "secure_store",
    private val alias: String = "edustream_api_key",
) {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    @Volatile private var cached: String? = null

    fun hasKey(): Boolean = apiKey() != null

    fun apiKey(): String? {
        cached?.let { return it }
        val ct = prefs.getString(KEY_CT, null) ?: return null
        val iv = prefs.getString(KEY_IV, null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(ct, Base64.NO_WRAP)), Charsets.UTF_8).also { cached = it }
        } catch (_: Exception) {
            null // keystore reset (e.g. device credentials changed): the student simply enters the key again
        }
    }

    fun save(key: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
        cached = key
    }

    fun clear() {
        prefs.edit().clear().apply()
        cached = null
    }

    /** For display only: "SCIE••••-KEY". */
    fun masked(): String? = apiKey()?.let { k -> if (k.length <= 8) "••••" else k.take(4) + "••••" + k.takeLast(4) }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_CT = "api_key_ct"
        const val KEY_IV = "api_key_iv"
    }
}

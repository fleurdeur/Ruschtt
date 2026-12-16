package app.absentmotion.ai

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
 * The Gemini key never touches ordinary preferences, scene XML, crash logs or
 * the MCP surface.  It is encrypted with an AES-GCM key held by Android
 * Keystore, so the ciphertext is useless after a backup restore to another
 * device and cannot be read by another app.
 */
object AgentSecrets {
    private const val PREFS = "agent_secrets"
    private const val CIPHER = "gemini_api_key"
    private const val IV = "gemini_api_key_iv"
    private const val ALIAS = "ruschtt.agent.gemini"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun read(context: Context): String = readSlot(context, CIPHER)

    fun write(context: Context, value: String) = writeSlot(context, CIPHER, value)

    /** Reads another named secret (e.g. a third-party integration token) stored
     *  under the same Keystore key. The slot name is its prefs key. */
    fun readSlot(context: Context, slot: String): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encoded = prefs.getString(slot, null) ?: return ""
        val iv = prefs.getString(slot + "_iv", null) ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key() ?: return "", GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun writeSlot(context: Context, slot: String, value: String) {
        val clean = value.trim()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (clean.isEmpty()) {
            prefs.edit().remove(slot).remove(slot + "_iv").apply()
            return
        }
        val secret = key() ?: return
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            val encrypted = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString(slot, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(slot + "_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        }
    }

    fun clear(context: Context) {
        // Only the Gemini slot: other secrets (e.g. Discord OAuth tokens) survive.
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(CIPHER).remove(IV).apply()
    }

    fun present(context: Context): Boolean = read(context).isNotBlank()

    private fun key(): SecretKey? = runCatching {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: newKey()
    }.getOrNull()

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }
}

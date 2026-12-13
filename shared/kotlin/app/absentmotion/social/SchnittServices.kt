package app.absentmotion.social

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.globalState
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Ruschtt's free backends: one Cloudflare Worker (same deployment that
 * already serves the community preset shelf) plus Google sign-in.
 * Everything social lives behind these constants so the worker can be
 * repointed in one place. Worker source: `worker/` in the repo root.
 */
object SchnittServices {
    const val WORKER = "https://schnitt-community.darkest.workers.dev"
    const val HOST = "schnitt-community.darkest.workers.dev"
    const val AUTH_API = "$WORKER/api/auth"
    const val COMMUNITY_API = "$WORKER/api/community"
    const val AVISO_URL = "$WORKER/aviso"

    /**
     * Google OAuth web client ID for "Continue with Google". Creating the
     * OAuth clients is free (Google Cloud console) — see worker/README.md.
     * Empty means the Google button explains the setup instead of failing.
     */
    const val GOOGLE_WEB_CLIENT_ID = "53677464742-02jc65dgb6cp2q55ivfg4qpj3u7srgqa.apps.googleusercontent.com"

    const val JSON_MAX_BYTES = 1024L * 1024
    const val AVATAR_MAX_BYTES = 512L * 1024
    const val IMAGE_MAX_BYTES = 8L * 1024 * 1024
    const val VIDEO_MAX_BYTES = 90L * 1024 * 1024
    const val PROJECT_MAX_BYTES = 50L * 1024 * 1024
    const val PRESET_MAX_BYTES = 1024L * 1024
}

/**
 * Encrypted store for the social session token and email, mirroring
 * AgentSecrets: AES-GCM with a key held in Android Keystore, so the
 * ciphertext is useless outside this device.
 */
object SchnittSocialVault {
    private const val PREFS = "ruschtt_social_vault"
    private const val ALIAS = "ruschtt.social.session.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TOKEN = "token"
    private const val EMAIL = "email"

    fun token(context: Context): String = read(context, TOKEN)
    fun email(context: Context): String = read(context, EMAIL)

    fun save(context: Context, token: String, email: String) {
        write(context, TOKEN, token)
        write(context, EMAIL, email)
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun read(context: Context, name: String): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encoded = prefs.getString("$name.ct", null) ?: return ""
        val iv = prefs.getString("$name.iv", null) ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key() ?: return "", GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun write(context: Context, name: String, value: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (value.isEmpty()) {
            prefs.edit().remove("$name.ct").remove("$name.iv").apply()
            return
        }
        val secret = key() ?: return
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString("$name.ct", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString("$name.iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        }
    }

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

/** Live social session, observed by the community UI. */
object SchnittSession {
    var loaded by globalState { mutableStateOf(false) }
    var token by globalState { mutableStateOf("") }
    var email by globalState { mutableStateOf("") }
    // Stable per-install id for anonymous/guest viewers, so a post's view
    // count doesn't grow every time the same guest reopens it. Random,
    // stored locally, never tied to an account or personal data.
    var viewerId by globalState { mutableStateOf("") }

    val signedIn: Boolean get() = token.isNotBlank()

    fun load(context: Context) {
        if (loaded) return
        token = SchnittSocialVault.token(context)
        email = SchnittSocialVault.email(context)
        val prefs = context.getSharedPreferences("ruschtt_social_viewer", Context.MODE_PRIVATE)
        viewerId = prefs.getString("viewerId", null)
            ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("viewerId", it).apply() }
        loaded = true
    }

    fun save(context: Context, newToken: String, newEmail: String) {
        token = newToken
        email = newEmail
        SchnittSocialVault.save(context, newToken, newEmail)
    }

    fun clear(context: Context) {
        token = ""
        email = ""
        SchnittSocialVault.clear(context)
    }
}

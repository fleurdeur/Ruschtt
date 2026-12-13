package app.absentmotion.ai

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Discord OAuth2 (Authorization Code + PKCE, public client) for the
 * `sdk.social_layer_presence` scope — the same legitimate flow Android RPC
 * apps use: the user authorizes Ruschtt's Discord application in the
 * browser, Discord redirects back to our callback activity, and we trade
 * the code for access/refresh tokens (no client secret, PKCE S256).
 * Tokens live in [AgentSecrets] slots and are refreshed silently when
 * they expire. This OAuth sign-in is the only phone presence credential:
 * Ruschtt has no manual Discord account-token field.
 */
internal object DiscordAuthCoordinator {
    val redirects = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 1)
    fun emit(uri: Uri) {
        redirects.tryEmit(uri)
    }
}

internal object DiscordOAuth {
    const val ACCESS_SLOT = "discord_access_token"
    const val REFRESH_SLOT = "discord_refresh_token"
    const val EXPIRES_SLOT = "discord_token_expires_at"
    const val ACCOUNT_SLOT = "discord_account_name"
    const val SCOPE_SLOT = "discord_oauth_scope"

    /** Scopes Ruschtt presence needs from Discord. The gateway only works
     *  with [PRESENCE_SCOPE]; the others label the signed-in account. */
    const val PRESENCE_SCOPE = "sdk.social_layer_presence"
    val REQUIRED_SCOPES: List<String> = listOf("openid", "identify", PRESENCE_SCOPE)

    /** Required scopes absent from [granted] (empty = all granted). */
    fun missingScopes(granted: Collection<String>): List<String> =
        REQUIRED_SCOPES.filter { it !in granted }
    private const val STATE_SLOT = "discord_oauth_state"
    private const val VERIFIER_SLOT = "discord_oauth_verifier"
    // Pre-OAuth builds stored a manually pasted Discord account token here.
    // It is never read anymore; clearing the slot on upgrade/sign-in deletes
    // that risky credential from device storage.
    /** Direct Discord account token (Kizzy-style sign-in), stored encrypted. */
    const val MANUAL_TOKEN_SLOT = "discord_token"
    private const val LEGACY_MANUAL_TOKEN_SLOT = MANUAL_TOKEN_SLOT

    fun manualToken(context: Context): String =
        AgentSecrets.readSlot(context.applicationContext, MANUAL_TOKEN_SLOT).trim()

    private const val REDIRECT_SLOT = "discord_oauth_redirect"

    /**
     * Discord only supports the `discord-<application_id>` custom scheme
     * for native-app OAuth redirects (any other scheme is rejected with
     * "redirect url ... is not supported by client"). The application ID
     * is embedded at build time ([BuildConfig.DISCORD_APPLICATION_ID],
     * Ruschtt's own Discord app); a user-supplied ID from Settings is only
     * a fallback for desktop-IPC-style setups and cannot round-trip on
     * Android because the manifest scheme must match the embedded ID.
     */
    fun embeddedClientId(): String = app.absentmotion.BuildConfig.DISCORD_APPLICATION_ID.trim()

    fun effectiveClientId(supplied: String): String =
        embeddedClientId().ifBlank { supplied.trim() }

    fun redirectUri(clientId: String): String = "discord-${clientId.trim()}:/oauth/callback"

    fun redirectScheme(clientId: String): String = "discord-${clientId.trim()}"

    private const val AUTHORIZE = "https://discord.com/oauth2/authorize"
    private const val TOKEN_ENDPOINT = "https://discord.com/api/oauth2/token"
    private const val USER_ENDPOINT = "https://discord.com/api/v10/users/@me"
    private const val TIMEOUT_MS = 15_000
    private const val EXPIRY_SKEW_MS = 60_000L

    data class Session(val state: String, val verifier: String, val authorizationUri: Uri)

    fun createSession(context: Context, clientId: String): Session? {
        val id = effectiveClientId(clientId)
        if (id.isEmpty()) return null
        val state = randomUrlSafe(32)
        val verifier = randomUrlSafe(64)
        val challenge = sha256Base64Url(verifier)
        AgentSecrets.writeSlot(context.applicationContext, STATE_SLOT, state)
        AgentSecrets.writeSlot(context.applicationContext, VERIFIER_SLOT, verifier)
        AgentSecrets.writeSlot(context.applicationContext, REDIRECT_SLOT, redirectUri(id))
        val uri = Uri.parse(AUTHORIZE).buildUpon()
            .appendQueryParameter("client_id", id)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", redirectUri(id))
            .appendQueryParameter("scope", REQUIRED_SCOPES.joinToString(" "))
            // Always show the consent screen so Discord cannot silently
            // reuse an old authorization that is missing our scopes.
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
        return Session(state, verifier, uri)
    }

    /** Validates the redirect, exchanges the code, stores the session. */
    suspend fun completeAuthorization(context: Context, redirect: Uri, clientId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val appCtx = context.applicationContext
                val expectedState = AgentSecrets.readSlot(appCtx, STATE_SLOT)
                val verifier = AgentSecrets.readSlot(appCtx, VERIFIER_SLOT)
                val expectedRedirect = AgentSecrets.readSlot(appCtx, REDIRECT_SLOT)
                    .ifBlank { redirectUri(effectiveClientId(clientId)) }
                require(redirect.scheme == Uri.parse(expectedRedirect).scheme) { "Unexpected Discord redirect" }
                require(redirect.path == "/oauth/callback") { "Unexpected Discord redirect target" }
                require(redirect.getQueryParameter("state") == expectedState && expectedState.isNotEmpty()) {
                    "Discord authorization state mismatch"
                }
                redirect.getQueryParameter("error")?.let { error ->
                    throw IllegalStateException(redirect.getQueryParameter("error_description") ?: error)
                }
                val code = requireNotNull(redirect.getQueryParameter("code")) { "Missing authorization code" }
                // Must be the same effective id the authorize URL used:
                // callers pass the (often blank) Settings field, while
                // createSession substitutes the build-embedded id — sending
                // the raw blank value here made Discord reject the exchange.
                val effectiveId = effectiveClientId(clientId)
                require(effectiveId.isNotBlank()) { "Missing Discord application ID" }
                val tokens = postForm(
                    TOKEN_ENDPOINT,
                    mapOf(
                        "client_id" to effectiveId,
                        "grant_type" to "authorization_code",
                        "code" to code,
                        "redirect_uri" to expectedRedirect,
                        "code_verifier" to verifier,
                    ),
                )
                storeTokens(appCtx, tokens, fallbackRefresh = null)
                clearLegacyManualToken(appCtx)
                AgentSecrets.writeSlot(appCtx, STATE_SLOT, "")
                AgentSecrets.writeSlot(appCtx, VERIFIER_SLOT, "")
                // Best-effort account label for the settings row.
                val access = tokens.optString("access_token")
                if (access.isNotBlank()) {
                    runCatching {
                        val me = getJson(USER_ENDPOINT, access)
                        val name = me.optString("global_name").ifBlank { me.optString("username") }
                        if (name.isNotBlank()) AgentSecrets.writeSlot(appCtx, ACCOUNT_SLOT, name)
                    }
                }
            }
        }

    /**
     * A currently-valid OAuth access token, refreshing inline when expired.
     * Returns null when signed out or the refresh fails (an expired token
     * must never be sent to the gateway — Discord rejects the identify and
     * presence silently never shows). Blocking — background thread only.
     */
    fun validAccessTokenBlocking(context: Context, clientId: String): String? {
        val appCtx = context.applicationContext
        val access = AgentSecrets.readSlot(appCtx, ACCESS_SLOT)
        if (access.isBlank()) return null
        val expiresAt = AgentSecrets.readSlot(appCtx, EXPIRES_SLOT).toLongOrNull() ?: 0L
        if (expiresAt == 0L || System.currentTimeMillis() + EXPIRY_SKEW_MS < expiresAt) return access
        val refresh = AgentSecrets.readSlot(appCtx, REFRESH_SLOT)
        val effective = effectiveClientId(clientId)
        if (refresh.isBlank() || effective.isBlank()) return null
        return runCatching {
            val tokens = postForm(
                TOKEN_ENDPOINT,
                mapOf(
                    "client_id" to effective,
                    "grant_type" to "refresh_token",
                    "refresh_token" to refresh,
                ),
            )
            storeTokens(appCtx, tokens, fallbackRefresh = refresh)
            tokens.optString("access_token").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun clearSession(context: Context) {
        val appCtx = context.applicationContext
        AgentSecrets.writeSlot(appCtx, ACCESS_SLOT, "")
        AgentSecrets.writeSlot(appCtx, REFRESH_SLOT, "")
        AgentSecrets.writeSlot(appCtx, EXPIRES_SLOT, "0")
        AgentSecrets.writeSlot(appCtx, ACCOUNT_SLOT, "")
        AgentSecrets.writeSlot(appCtx, SCOPE_SLOT, "")
        AgentSecrets.writeSlot(appCtx, REDIRECT_SLOT, "")
        clearLegacyManualToken(appCtx)
    }

    /** Deletes any pre-OAuth manually pasted Discord account token. */
    fun clearLegacyManualToken(context: Context) {
        AgentSecrets.writeSlot(context.applicationContext, LEGACY_MANUAL_TOKEN_SLOT, "")
    }

    fun signedIn(context: Context): Boolean =
        AgentSecrets.readSlot(context.applicationContext, ACCESS_SLOT).isNotBlank()

    fun accountName(context: Context): String =
        AgentSecrets.readSlot(context.applicationContext, ACCOUNT_SLOT)

    /** Scopes Discord actually granted on the last authorization/refresh. */
    fun grantedScopes(context: Context): Set<String> =
        AgentSecrets.readSlot(context.applicationContext, SCOPE_SLOT)
            .split(' ', '\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /**
     * Automatic scope check: true only when Discord granted every scope
     * presence needs. Tokens issued before scope tracking (no stored
     * scope) fail the check and must reconnect once with consent.
     */
    fun hasRequiredScopes(context: Context): Boolean =
        missingScopes(grantedScopes(context)).isEmpty()

    /**
     * Whether presence may attempt the gateway: false only when Discord
     * positively granted a scope set without the presence scope. Unknown
     * (legacy token with no stored scope) still attempts — Discord itself
     * rejects the identify if the scope really is missing, and the
     * gateway surfaces that instead of silently never showing.
     */
    fun presenceScopeGranted(context: Context): Boolean {
        val granted = grantedScopes(context)
        return granted.isEmpty() || PRESENCE_SCOPE in granted
    }

    private fun storeTokens(context: Context, tokens: JSONObject, fallbackRefresh: String?) {
        val access = tokens.optString("access_token")
        if (access.isNotBlank()) AgentSecrets.writeSlot(context, ACCESS_SLOT, access)
        val refresh = tokens.optString("refresh_token").ifBlank { fallbackRefresh ?: "" }
        if (refresh.isNotBlank()) AgentSecrets.writeSlot(context, REFRESH_SLOT, refresh)
        val expiresIn = tokens.optLong("expires_in", 0)
        val expiresAt = if (expiresIn > 0) System.currentTimeMillis() + expiresIn * 1000 else 0L
        AgentSecrets.writeSlot(context, EXPIRES_SLOT, expiresAt.toString())
        // Remember exactly which scopes Discord granted so presence can
        // verify them automatically (see hasRequiredScopes).
        val scope = tokens.optString("scope")
        if (scope.isNotBlank()) AgentSecrets.writeSlot(context, SCOPE_SLOT, scope)
    }

    private fun postForm(url: String, params: Map<String, String>): JSONObject {
        val body = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val status = conn.responseCode
        val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
            ?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
        conn.disconnect()
        check(status in 200..299) { "Discord token request failed ($status)" }
        return JSONObject(text)
    }

    private fun getJson(url: String, bearerToken: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("Accept", "application/json")
        }
        val status = conn.responseCode
        val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
            ?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
        conn.disconnect()
        check(status in 200..299) { "Discord user request failed ($status)" }
        return JSONObject(text)
    }

    private fun randomUrlSafe(bytes: Int): String {
        val buf = ByteArray(bytes)
        SecureRandom().nextBytes(buf)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
    }

    private fun sha256Base64Url(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }
}

package androidx.credentials

import android.content.Context
import android.os.Bundle

/**
 * Desktop stand-ins for Credential Manager: Google sign-in is Android-only,
 * so getCredential always fails and callers fall back to their error path.
 */
class Credential internal constructor(val type: String, val data: Bundle)

class GetCredentialResponse(val credential: Credential)

class GetCredentialRequest private constructor() {
    class Builder {
        fun addCredentialOption(option: Any): Builder = this
        fun build(): GetCredentialRequest = GetCredentialRequest()
    }
}

class CredentialManager private constructor() {
    suspend fun getCredential(context: Context, request: GetCredentialRequest): GetCredentialResponse {
        throw IllegalStateException("Credential Manager is not available on desktop")
    }

    companion object {
        @JvmStatic fun create(context: Context): CredentialManager = CredentialManager()
    }
}

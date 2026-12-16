package com.google.android.libraries.identity.googleid

import android.os.Bundle

class GetGoogleIdOption private constructor() {
    class Builder {
        fun setFilterByAuthorizedAccounts(filterByAuthorizedAccounts: Boolean): Builder = this
        fun setServerClientId(serverClientId: String): Builder = this
        fun build(): GetGoogleIdOption = GetGoogleIdOption()
    }
}

class GoogleIdTokenCredential(val idToken: String) {
    companion object {
        const val TYPE_GOOGLE_ID_TOKEN_CREDENTIAL = "com.google.android.libraries.identity.googleid.GOOGLE_ID_TOKEN_CREDENTIAL"

        @JvmStatic fun createFrom(data: Bundle): GoogleIdTokenCredential = GoogleIdTokenCredential("")
    }
}

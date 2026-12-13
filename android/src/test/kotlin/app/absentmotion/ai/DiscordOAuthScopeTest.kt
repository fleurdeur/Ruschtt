package app.absentmotion.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordOAuthScopeTest {
    @Test fun missingScopesReportsEveryRequiredScope() {
        assertEquals(DiscordOAuth.REQUIRED_SCOPES, DiscordOAuth.missingScopes(emptyList()))
        assertEquals(
            listOf("openid", "identify"),
            DiscordOAuth.missingScopes(listOf(DiscordOAuth.PRESENCE_SCOPE)),
        )
    }

    @Test fun redirectUsesDiscordAppScheme() {
        assertEquals("discord-1234567890:/oauth/callback", DiscordOAuth.redirectUri("1234567890"))
        assertEquals("discord-1234567890", DiscordOAuth.redirectScheme(" 1234567890 "))
    }

    @Test fun allGrantedScopesPass() {
        assertTrue(DiscordOAuth.missingScopes(DiscordOAuth.REQUIRED_SCOPES + "guilds").isEmpty())
        assertTrue(DiscordOAuth.PRESENCE_SCOPE in DiscordOAuth.REQUIRED_SCOPES)
    }
}

package app.absentmotion

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.absentmotion.ai.DiscordAuthCoordinator

/** Receives the Discord OAuth redirect (ruschtt:/oauth/callback?...), hands
 *  it to the settings flow, and finishes immediately. */
class DiscordOAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        finish()
    }

    private fun handleIntent(intent: Intent?) {
        intent?.data?.let(DiscordAuthCoordinator::emit)
    }
}

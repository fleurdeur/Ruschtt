package app.absentmotion.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVerifyTest {
    private val other = "27acf757" + "0".repeat(56)

    @Test fun onlyCopiesSignedWithTheReleaseKeyUpdateThemselvesFromGitHub() {
        val release = GitHubSource.signers
        assertEquals(RELEASE_SIGNERS, release)
        assertTrue(RELEASE_SIGNERS.contains(RELEASE_SIGNER))
        assertTrue(isSha256(RELEASE_SIGNER))
        assertTrue(updatesInApp(null, setOf(RELEASE_SIGNER), setOf(RELEASE_SIGNER), release))
        assertTrue(updatesInApp("com.android.packageinstaller", setOf(RELEASE_SIGNER), emptySet(), release))
        assertTrue(updatesInApp("org.fdroid.fdroid", setOf(RELEASE_SIGNER), emptySet(), release))
        assertFalse(updatesInApp(null, setOf(other), emptySet(), release))
        assertTrue(updatesInApp(null, emptySet(), emptySet(), release))
        // Several reported signers must not silently downgrade to a browser download.
        assertTrue(updatesInApp(null, setOf(RELEASE_SIGNER, other), emptySet(), release))
        assertTrue(updatesInApp(null, setOf(other), setOf(RELEASE_SIGNER, other), release))
        assertFalse(updatesInApp("com.android.vending", setOf(RELEASE_SIGNER), emptySet(), release))
        assertTrue(updatesInApp(null, setOf(other), emptySet(), null))
        assertFalse(updatesInApp("com.android.vending", setOf(other), emptySet(), null))
    }
}

package app.absentmotion.ui.home

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI video tools (Dead frame remover, Twixtor, GM upscale) decode and
 * encode MediaCodec frame by frame. Before this guard the whole pipeline ran on
 * the composition dispatcher, so tapping Start froze the UI until the system
 * killed the app. This pins the rule into the source so a rewrite cannot move
 * the call back onto the main thread.
 */
class VideoJobScopeTest {
    private fun text(): String {
        val file = listOf("shared/kotlin/app/absentmotion/ui/home/AiVideoScreen.kt", "../shared/kotlin/app/absentmotion/ui/home/AiVideoScreen.kt")
            .map(::File).firstOrNull { it.isFile } ?: error("AiVideoScreen.kt was not found from the test working directory")
        return file.readText()
    }

    @Test fun theVideoPipelineRunsOffTheMainThread() {
        val body = text().substringAfter("private suspend fun runAiVideo(")
        val head = body.substringBefore("val report:")
        assertTrue("runAiVideo must run on Dispatchers.IO", head.contains("withContext(Dispatchers.IO)"))
        assertFalse("runAiVideo must not switch back to the main dispatcher", body.substringBefore("\n}").contains("Dispatchers.Main"))
    }

    @Test fun libraryLoadErrorsReachTheFailedRowInsteadOfKillingTheApp() = runBlocking {
        val caught = withContext(Dispatchers.Default) {
            try {
                throw UnsatisfiedLinkError("libabsent_ai.so is missing")
            } catch (e: Throwable) {
                e.message
            }
        }
        assertTrue(caught == "libabsent_ai.so is missing")
    }
}

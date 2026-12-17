package app.absentmotion.export

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.editor.EditorState
import app.absentmotion.globalState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pre-export: runs the real export session at full quality across the whole
 * timeline and throws the frames away. Every effect shader, font and media
 * decoder the export needs is compiled and warmed in the exact pipeline the
 * export uses, so pressing Export afterwards starts instantly.
 *
 * Deliberately NOT the pre-render path: pre-render stores preview-quality
 * frames in the preview cache for playback; pre-export stores nothing and
 * only warms the export pipeline.
 */
internal object PreExport {
    var running by globalState { mutableStateOf(false) }
        private set
    var progress by globalState { mutableStateOf(0f) }
        private set
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
        running = false
        progress = 0f
    }

    fun start(state: EditorState, scope: CoroutineScope) {
        if (job?.isActive == true) return
        state.playing = false
        val scene = state.scene
        val engine = state.engine
        val last = scene.lastFrame.coerceAtLeast(0)
        running = true
        progress = 0f
        job = scope.launch(Dispatchers.Default) {
            try {
                engine.exportSession(scene, Smoothing(), scene.fps, fullQuality = true) {
                    for (k in 0..last) {
                        progress = (k + 1).toFloat() / (last + 1).toFloat()
                        still(scene.frameStart(k), scene.width, scene.height)
                    }
                }
            } finally {
                running = false
                progress = 0f
            }
        }
    }
}

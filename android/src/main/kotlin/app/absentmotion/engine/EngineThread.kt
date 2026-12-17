package app.absentmotion.engine

import android.graphics.Rect
import android.graphics.Bitmap
import android.content.Context
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import app.absentmotion.R
import app.absentmotion.audio.AudioEngine
import app.absentmotion.export.exportCheck
import app.absentmotion.i18n.AppText
import app.absentmotion.i18n.txt
import app.absentmotion.export.Smoothing
import app.absentmotion.media.VideoLibrary
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.absentmotion.effects.AddedEffect
import app.absentmotion.effects.AddedEffectPreview
import app.absentmotion.effects.AddedEffectStore
import app.absentmotion.effects.addedEffectSample
import app.absentmotion.effects.changeAddedEffects
import app.absentmotion.effects.previewAddedEffect
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectDefinition
import org.json.JSONArray
import org.json.JSONObject
import app.absentmotion.media.MediaLibrary
import app.absentmotion.media.Mesh
import app.absentmotion.model.modelUris
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.prepareText
import app.absentmotion.model.fontNames
import app.absentmotion.model.font
import app.absentmotion.model.Scene
import app.absentmotion.model.imageUris
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object EngineDebug {
    @Volatile var failStart: String? = null
    @Volatile var forceGl = false
    @Volatile var failCheck: String? = null
}

class EngineThread(private val background: Int, context: Context? = null, private val preferOpenGl: () -> Boolean = { false }) {
    private val gpuCheck = context?.let { GpuCheck(it.applicationContext) }
    internal val appContext = context?.applicationContext
    private val gpuCache = context?.cacheDir
    // THREAD_PRIORITY_DISPLAY: the render thread competes with UI, not with
    // background work, so Android schedules it ahead of ordinary threads.
    private var thread = HandlerThread("am-engine", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private var handler = Handler(thread.looper)
    private var dispatcher = handler.asCoroutineDispatcher()
    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val fonts = context?.let { FontLibrary(it) }
    private var fontJob: Job? = null
    private var effectLabelsJob: Job? = null
    private var fontNames = emptyList<String>()
    private val media = context?.let { MediaLibrary(it, this) }
    private val videos = context?.let { VideoLibrary(it, this) }
    val audio = context?.let { AudioEngine(it) }
    private val captureLock = Mutex()
    @Volatile private var lastRenderDoneNs = System.nanoTime()
    @Volatile private var lastRequestNs = 0L
    @Volatile private var rendersSinceRecover = 0L
    @Volatile private var warmingUp = false
    @Volatile private var lastRecoverNs = 0L
    @Volatile private var recoverCooldownNs = 10_000_000_000L
    private val watchdogThread = HandlerThread("am-engine-watch").apply { start() }
    private val watchdogHandler = Handler(watchdogThread.looper)
    private val watchdog = object : Runnable {
        override fun run() {
            if (closed) return
            watchdogCheck()
            watchdogHandler.postDelayed(this, 1000L)
        }
    }

    init {
        watchdogHandler.postDelayed(watchdog, 1000L)
    }

    private fun watchdogCheck() {
        if (closed || capturing) return
        val now = System.nanoTime()
        // Shader compilation (scene warmup, first renders of a heavy graph)
        // can take seconds on Mali/Adreno and looks exactly like a wedge.
        // Replacing the thread then restarts the compile storm from zero and
        // marks a healthy backend bad, so: wait through compilation, allow a
        // long grace period before the first successful render after a
        // recovery, and only mark the backend bad when renders had actually
        // been flowing (a genuine mid-playback hang).
        if (warmingUp) { lastRenderDoneNs = now; return }
        if (lastRequestNs <= lastRenderDoneNs) return
        val thresholdNs = if (rendersSinceRecover == 0L) 30_000_000_000L else 4_000_000_000L
        if (now - lastRenderDoneNs < thresholdNs) return
        if (now - lastRecoverNs < recoverCooldownNs) return
        lastRecoverNs = now
        recoverCooldownNs = minOf(recoverCooldownNs * 2, 60_000_000_000L)
        Log.e("AMEngine", "preview render wedged for ${(now - lastRenderDoneNs) / 1_000_000} ms; replacing engine thread")
        if (rendersSinceRecover > 0) engine?.let { gpuCheck?.markBad(it.openGl) }
        rendersSinceRecover = 0
        lost = true
        engine = null
        installed = null
        target = 0L
        val old = thread
        thread = HandlerThread("am-engine", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        handler = Handler(thread.looper)
        dispatcher = handler.asCoroutineDispatcher()
        runCatching { old.quitSafely() }
        lastRenderDoneNs = now
        requestRender()
    }
    private var capturing = false
    @Volatile var lastStillMs = 0.0
        private set
    @Volatile var renderEmaMs = 0f
    @Volatile private var firstFrameNode: Any? = null
        private set
    @Volatile private var requestedView: PreviewView? = null
    @Volatile private var playing = false
    private val effectCatalog = MutableStateFlow(EffectCatalog(message = AppText.get(R.string.engine_loading_effects)))
    val effects = effectCatalog.asStateFlow()

    /** Waits until the parsed catalog is published. Effects compile in the background after that. */
    internal suspend fun awaitEffects() { catalogReady.await() }

    /** Waits until every effect shader has been compiled into the native engine. */
    internal suspend fun awaitEffectsLoaded() { effectJob?.join() }

    /** Loads one effect in the background so a new effect shows without blocking the caller. */
    fun loadEffectAsync(definition: EffectDefinition) {
        mediaScope.launch {
            runCatching {
                withContext(dispatcher) {
                    val status = runCatching { engine().loadEffect(definition.runtimeXml()) }
                        .getOrElse { "shader error: ${it.message}" }.substringBefore('\n')
                    if (status == "ok") {
                        loadedEffects += definition.id
                    } else {
                        failedEffects += definition.id
                        publishEffectStatus(definition.id, status)
                    }
                }
            }
            withContext(dispatcher) { renderNow() }
        }
    }

    internal suspend fun previewAddedEffects(context: Context, added: List<AddedEffect>, pictured: Set<String> = emptySet()): List<AddedEffectPreview> {
        if (added.isEmpty()) return emptyList()
        val sample = withContext(Dispatchers.IO) { runCatching { addedEffectSample(context) }.getOrNull() }
        return try {
            withContext(dispatcher) {
                check(!closed)
                NativeEngine(engine().backend).use { preview ->
                    added.map {
                        coroutineContext.ensureActive()
                        previewAddedEffect(preview, it, sample.takeIf { _ -> it.definition.key !in pictured })
                    }
                }
            }
        } finally {
            sample?.recycle()
        }
    }

    internal suspend fun updateAddedEffects(store: AddedEffectStore, add: List<AddedEffectPreview> = emptyList(), remove: EffectDefinition? = null, newerOnly: Boolean = false): Boolean {
        awaitEffects()
        return captureLock.withLock {
            withContext(dispatcher) {
                val native = engine()
                val (catalog, success) = effects.value.changeAddedEffects(store, add, remove, native::loadEffect, newerOnly)
                effectCatalog.value = catalog
                native.forgetHeld()
                requestRender()
                success
            }
        }
    }

    internal suspend fun updateAddedEffectPlacement(change: (EffectCatalog) -> EffectCatalog) {
        awaitEffects()
        withContext(dispatcher) {
            if (!closed) effectCatalog.value = change(effectCatalog.value)
        }
    }

    fun relabelEffects(context: Context) {
        effectLabelsJob?.cancel()
        val local = context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration))
        effectLabelsJob = mediaScope.launch {
            catalogReady.await()
            val labels = EffectCatalog.read(local)
            withContext(dispatcher) {
                if (!closed) {
                    effectCatalog.value = labels.withRuntimeStatusFrom(effectCatalog.value)
                    runCatching { scene?.let { loadSceneEffects(engine(), it) } }
                    renderNow()
                }
            }
        }
    }

    suspend fun effectCheck(directory: File) {
        effectJob?.join()
        val catalog = effectCatalog.value
        val entries = JSONArray()
        for (def in catalog.definitions) {
            val entry = JSONObject().put("id", def.id).put("status", def.status).put("category", def.category)
            if (def.available) entry.put("render", if (renderCheck(def)) "ok" else "empty")
            entries.put(entry)
        }
        val report = JSONObject().put("count", entries.length()).put("effects", entries)
        catalog.message?.let { report.put("error", it) }
        withContext(Dispatchers.IO) { File(directory, "effectcheck.json").writeText(report.toString(2)) }
    }

    private suspend fun renderCheck(def: EffectDefinition): Boolean = captureLock.withLock {
        withContext(dispatcher) {
            if (closed) return@withContext false
            applyPending()
            val shown = scene
            val xml = "<scene title=\"effectcheck\" width=\"256\" height=\"256\" fps=\"30\" totalTime=\"1000\" bgcolor=\"#00000000\">" +
                "<shape id=\"1\" label=\"t\" startTime=\"0\" endTime=\"999\" fillType=\"color\" s=\".rect\"><transform><location value=\"128,128,0\"/></transform>" +
                "<fillColor value=\"#ffc8503c\"/><property name=\"size\" type=\"vec2\" value=\"160,160\"/>" +
                def.instance().toXml().substringAfter("?>") + "</shape></scene>"
            try {
                setEngineScene(Scene.parse(xml))
                val pixels = engine().still(100.0, 128, 128)
                pixels != null && (3 until pixels.size step 4).any { pixels[it].toInt() != 0 }
            } finally { shown?.let { setEngineScene(it) } }
        }
    }

    @Volatile private var closed = false
    @Volatile private var mediaJob: Job? = null
    @Volatile private var mediaScene: Scene? = null
    private val pictureRevision = MutableStateFlow(0L)
    val mediaRevision = pictureRevision.asStateFlow()
    private val pictureLoads = PictureLoads()
    private val installedSources = MutableStateFlow<Map<String, String>>(emptyMap())
    val sources = installedSources.asStateFlow()
    val instance = instances.incrementAndGet()
    private val refreshes = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var checkedRefresh = 0L
    val sourcesChecked: Boolean get() = checkedRefresh == refreshes.get()

    internal fun publishSource(uri: String, identity: String?) = installedSources.update {
        if (it[uri] == identity) it else if (identity == null) it - uri else it + (uri to identity)
    }

    fun textIdentity(revision: Long): String = "$instance:$revision:${fonts?.androidEmoji() ?: false}"

    private var engine: NativeEngine? = null
    private var target = 0L
    private var surface: Surface? = null
    private var lost = false
    @Volatile var generation = 0
        private set
    @Volatile internal var simulateGpuLoss = false
    private var view: PreviewView? = null
    private var scene: Scene? = null

    private val pendingScene = PendingScene<Scene>()
    private var mediaKey: List<Any?>? = null
    private var mediaBudget: Int = Int.MIN_VALUE
    private val pendingView = AtomicReference<Pair<PreviewView, Long>?>(null)
    private val renderPosted = AtomicBoolean(false)
    private val retryRender = Runnable { requestRender() }
    private val viewSerial = java.util.concurrent.atomic.AtomicLong()
    private var shownSerial = 0L
    private val renderedView = MutableStateFlow(RenderedView(0L, -1))
    val rendered = renderedView.asStateFlow()
    @Volatile var renders = 0L
        private set

    init {
        fonts?.let { library -> mediaScope.launch {
            library.revision.collect {
                pendingScene.fontsChanged(); pictureRevision.update { it + 1 }; requestRender()
            }
        } }
    }
    private val catalogReady = kotlinx.coroutines.CompletableDeferred<Unit>().also { if (context == null) it.complete(Unit) }
    private val catalogComplete = kotlinx.coroutines.CompletableDeferred<Unit>().also { if (context == null) it.complete(Unit) }

    // Only touched on the engine dispatcher: loadEffect calls are serialized there.
    private val loadedEffects = mutableSetOf<String>()
    private val failedEffects = mutableSetOf<String>()

    private fun publishEffectStatus(id: String, status: String) {
        effectCatalog.update { cat ->
            if (cat.definitions.none { it.id == id && it.status != status }) cat
            else cat.copy(definitions = cat.definitions.map { if (it.id == id) it.copy(status = status) else it })
        }
    }

    private fun loadSceneEffects(native: NativeEngine, document: Scene) = loadSceneEffects(native, document.node)

    /** Compiles just the effects the given scene uses, so opening a project does not wait for the whole library. */
    private fun loadSceneEffects(native: NativeEngine, root: app.absentmotion.model.XmlNode) {
        val ids = LinkedHashSet<String>()
        fun visit(node: app.absentmotion.model.XmlNode) {
            if (node.name == "effect") node["id"]?.let { ids += it }
            node.children.forEach(::visit)
        }
        visit(root)
        if (ids.isEmpty() || ids.all { it in loadedEffects || it in failedEffects }) return
        val byId = effects.value.definitions.associateBy { it.id }
        for (id in ids) {
            if (id in loadedEffects || id in failedEffects) continue
            val def = byId[id] ?: continue
            val status = runCatching { native.loadEffect(def.runtimeXml()) }
                .getOrElse { "shader error: ${it.message}" }.substringBefore('\n')
            if (status == "ok") {
                loadedEffects += id
            } else {
                failedEffects += id
                publishEffectStatus(id, status)
            }
        }
    }

    private val effectJob = context?.let { app -> mediaScope.launch {
        // Phase 1: core pack (plus added packs) so the editor opens at once;
        // the full library follows in phase 2 without blocking the preview.
        val core = try {
            EffectCatalog.readCore(app)
        } catch (e: Exception) {
            EffectCatalog(message = "The effects could not be loaded")
        }
        if (!closed) effectCatalog.value = core
        catalogReady.complete(Unit)
        withContext(dispatcher) {
            if (!closed) {
                runCatching { scene?.let { loadSceneEffects(engine(), it) } }
                renderNow()
            }
        }
        // Phase 2: the full catalog (True pack, Alight/AEX imports, plugins,
        // extensions). Merge onto whatever is current so imports and added-pack
        // changes made meanwhile are not overwritten.
        val catalog = try {
            EffectCatalog.read(app)
        } catch (e: Exception) {
            core
        }
        if (!closed) {
            val current = effectCatalog.value
            var merged = catalog.withRuntimeStatusFrom(current)
            val known = merged.definitions.mapTo(HashSet()) { it.id }
            val extra = current.definitions.filter { it.id !in known && !it.isAdded }
            if (extra.isNotEmpty()) merged = merged.copy(definitions = merged.definitions + extra)
            effectCatalog.value = merged
        }
        catalogComplete.complete(Unit)
        // Effects compile into the native engine on demand (loadSceneEffects,
        // loadEffectAsync) instead of all at startup: compiling thousands of
        // shaders here starved the preview and burned minutes of CPU.
        withContext(dispatcher) { surviveLater(); renderNow() }
    } }

    private fun engine(): NativeEngine {
        check(!closed) { "engine closed" }
        if (engine?.failed == true || simulateGpuLoss && !capturing) {
            exportCheck(!capturing) { txt(R.string.engine_error_gpu_capture) }
            simulateGpuLoss = false
            target = 0L
            engine?.close()
            engine = null
            installed = null
            lost = true
        }
        return engine ?: startEngine().also { next ->
            engine = next
            app.absentmotion.library.CrashLogs.gpu = app.absentmotion.library.gpuText(next.info)
            if (lost) {
                lost = false
                generation++
                synchronized(shown) { topSurface() }?.let { attachSoon(it) }
                Handler(android.os.Looper.getMainLooper()).post(::refreshMedia)
            }
            loadedEffects.clear()
            failedEffects.clear()
            scene?.let { document ->
                val prepared = fonts?.prepareText(document, textTime) ?: document.node
                loadSceneEffects(next, prepared)
                next.setScene(prepared, gpuCache)
                installed = prepared
            }
        }
    }

    @Volatile private var startFailure: String? = null
    private var attachedOnce = false
    private var watchedFrames = -1
    private var watchPaused = false

    private fun checked(engine: NativeEngine): NativeEngine {
        val check = gpuCheck ?: return engine
        if (check.drawsRight(engine) || check.knownBad(gl = !engine.openGl)) return engine
        check.trying(gl = !engine.openGl)
        val other = runCatching { NativeEngine(if (engine.openGl) NativeEngine.Backend.GRAPHITE else NativeEngine.Backend.GL) }.getOrNull() ?: return engine
        if (!check.drawsRight(other)) {
            other.close()
            return engine
        }
        Log.w("AMEngine", "switched to ${if (other.openGl) "OpenGL" else "Vulkan"} because the check picture came out wrong")
        engine.close()
        return other
    }

    private fun riskyVulkan(): Boolean {
        gpuCheck?.trying(gl = false)
        return GpuCheck.vulkanRisky(NativeEngine.vulkanDevice()).also { if (it) Log.w("AMEngine", "this GPU starts with OpenGL") }
    }

    private fun startEngine(): NativeEngine {
        startFailure?.let { throw IllegalStateException(it) }
        return try {
            EngineDebug.failStart?.let { throw IllegalStateException(it) }
            gpuCheck?.recover()
            gpuCache?.let { dir -> runCatching { NativeEngine.usePipelineCache(dir, app.absentmotion.BuildConfig.VERSION_CODE) } }
            val waitForProof = app.absentmotion.Tier.compatible && appContext != null && !VulkanProbe.proven(appContext)
            val order = GpuCheck.startOrder(EngineDebug.forceGl || preferOpenGl() || waitForProof, gpuCheck?.state(gl = true), gpuCheck?.state(gl = false), ::riskyVulkan)
                .map { if (it) NativeEngine.Backend.GL else NativeEngine.Backend.GRAPHITE }
            if (order.isEmpty()) throw IllegalStateException(GpuCheck.BOTH_CLOSED)
            gpuCheck?.trying(order[0] == NativeEngine.Backend.GL)
            val first = runCatching { NativeEngine(order[0]) }
            (first.getOrNull() ?: run {
                val failed = first.exceptionOrNull()
                Log.w("AMEngine", "${order[0]} cannot start, trying ${order.getOrNull(1)}", failed)
                try {
                    val next = checkNotNull(order.getOrNull(1)) { "skipped because it closed the app while starting" }
                    gpuCheck?.trying(next == NativeEngine.Backend.GL)
                    NativeEngine(next)
                } catch (second: Throwable) {
                    val (vulkan, gl) = if (order[0] == NativeEngine.Backend.GL) second to failed else failed to second
                    throw IllegalStateException("${vulkan?.message ?: vulkan}; OpenGL: ${gl?.message ?: gl}", second)
                }
            }).let(::checked).also {
                app.absentmotion.Tier.openGl = it.openGl
                if (waitForProof && it.openGl) VulkanProbe.startOnce(appContext)
                gpuCheck?.trying(it.openGl)
                appContext?.getSystemService(android.app.ActivityManager::class.java)?.let { manager ->
                    val memory = android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
                    it.setTrailBudget(app.absentmotion.model.trailBudgetMb(memory.totalMem shr 20, manager.isLowRamDevice, manager.memoryClass, app.absentmotion.Tier.compatible || it.openGl))
                    it.setMemoryTight(manager.isLowRamDevice)
                }
                surviveLater()
            }
        } catch (t: Throwable) {
            val reason = t.message ?: t.toString()
            Log.e("AMEngine", "the engine cannot start", t)
            if (generation == 0 && !lost) startFailure = reason
            throw t as? Exception ?: IllegalStateException(reason, t)
        }
    }

    private var problemCheck: Deferred<String?>? = null

    @Synchronized fun startProblem(): Deferred<String?> =
        problemCheck?.takeUnless { it.isCompleted && startFailure.let { failure -> failure != null && failure != GpuCheck.BOTH_CLOSED } }
            ?: mediaScope.async {
                withContext(dispatcher) {
                    if (!closed) {
                        if (startFailure != GpuCheck.BOTH_CLOSED) startFailure = null
                        runCatching { engine() }
                    }
                    startFailure
                }
            }.also { problemCheck = it }

    private class Shown(val owner: Any) {
        var surface: Surface? = null
        var surfaceWidth: Int = 0
        var view: PreviewView? = null
    }

    private val shown = ArrayList<Shown>()

    class Still(val bitmap: android.graphics.Bitmap, val view: PreviewView, val owner: Any?)
    @Volatile var still: Still? = null
    private val presentedTo = MutableStateFlow<Surface?>(null)
    val presented = presentedTo.asStateFlow()
    private val requestedFlow = MutableStateFlow(0L to null as PreviewView?)
    val requested = requestedFlow.asStateFlow()
    val shownView: PreviewView? get() = view

    private fun topSurface(): Surface? = shown.lastOrNull { it.surface?.isValid == true }?.surface

    fun attach(owner: Any, surface: Surface? = null, width: Int = 0) {
        val top = synchronized(shown) {
            val entry = shown.firstOrNull { it.owner === owner } ?: Shown(owner).also { shown += it }
            if (surface != null) entry.surface = surface
            if (width > 0) entry.surfaceWidth = width
            topSurface()
        }
        if (surface != null && top === surface) attachSoon(surface, width = width)
    }

    fun forget(owner: Any) {
        val back = synchronized(shown) {
            val wasTop = shown.lastOrNull()?.owner === owner
            shown.removeAll { it.owner === owner }
            if (wasTop) shown.lastOrNull()?.view else null
        }
        back?.let(::setView)
    }

    private val attachSerial = java.util.concurrent.atomic.AtomicInteger()

    private fun attachSoon(surface: Surface, retry: Boolean = true, width: Int = 0): Boolean {
        val mine = attachSerial.incrementAndGet()
        return handler.post { if (mine == attachSerial.get()) attachNow(surface, retry, width) }
    }

    private fun attachNow(surface: Surface, retry: Boolean, width: Int = 0) {
        if (closed || synchronized(shown) { topSurface() } !== surface) return
        if (width > 0) synchronized(shown) { shown.lastOrNull { it.surface === surface }?.surfaceWidth = width }
        try {
            val previous = target
            target = 0L
            this.surface = null
            if (previous != 0L) engine().detach(previous)
            if (!attachedOnce) {
                attachedOnce = true
                gpuCheck?.trying(engine().openGl)
                watchedFrames = 0
                closeWatchLater()
            }
            target = engine().attach(surface, forEncoder = false)
            this.surface = surface
            mediaScene?.let { videos?.update(it, requestedView?.timeMs ?: 0, playing) }
            val own = synchronized(shown) { shown.lastOrNull { it.surface === surface }?.view } ?: return
            if (own !== view) pendingView.set(own to viewSerial.incrementAndGet())
            renderNow()
        } catch (e: Exception) {
            Log.e("AMEngine", "preview attachment failed", e)
            if (target == 0L) this.surface = surface
            if (retry) handler.postDelayed({ if (!closed && target == 0L && synchronized(shown) { topSurface() } === surface) attachSoon(surface, retry = false) }, 250)
        }
    }

    fun detach(surface: Surface) {
        synchronized(shown) { shown.forEach { if (it.surface === surface) it.surface = null } }
        val release = Runnable {
            if (this.surface === surface) {
                val previous = target
                target = 0L
                this.surface = null
                if (previous != 0L) engine?.detach(previous)
            }
        }
        if (android.os.Looper.myLooper() == handler.looper) {
            release.run()
        } else {
            // Never block the caller (the UI thread, from
            // surfaceDestroyed) on the engine: with a heavy scene the
            // GL thread can be busy for seconds and an unbounded await
            // was the ANR. Ordering is still safe: release and the
            // re-attach below are both posted to the same handler, so
            // they run in this order without waiting.
            handler.post(release)
        }
        val back = synchronized(shown) { topSurface() }
        if (back != null) attachSoon(back) else videos?.suspendPreview()
    }

    fun setScene(next: Scene) {
        pendingScene.set(next)
        fonts?.let { library ->
            val names = next.fontNames()
            if (names != fontNames) {
                fontNames = names
                fontJob = mediaScope.launch { names.forEach { library.resolve(it) } }
            }
        }
        if (media != null) {
            val previous = mediaScene
            mediaScene = next
            audio?.setScene(next)
            videos?.update(next, requestedView?.timeMs ?: 0, playing)
            val budget = app.absentmotion.media.ModelDetail.budget.value
            // Same scene tree and media list as last time: nothing for the media
            // loader to redo, and walking the tree for the key would be waste.
            val unchanged = previous != null && next.node === previous.node && next.media === previous.media && budget == mediaBudget
            if (!unchanged) {
                val key = listOf(next.node.imageUris(), next.node.modelUris(), next.media, budget)
                mediaBudget = budget
                if (previous == null || key != mediaKey) {
                    mediaKey = key
                    val serial = refreshes.get()
                    mediaJob?.cancel()
                    mediaJob = mediaScope.launch { media.update(next); pictureLoads.settled(next.node.imageUris()); checked(serial) }.also { loading -> loading.invokeOnCompletion { requestRender() } }
                }
            }
        }
        requestRender()
    }

    fun refreshMedia() {
        val next = mediaScene ?: return
        val serial = refreshes.incrementAndGet()
        mediaJob?.cancel()
        mediaJob = mediaScope.launch { media?.update(next); pictureLoads.settled(next.node.imageUris()); checked(serial); videos?.retry() }.also { loading -> loading.invokeOnCompletion { requestRender() } }
    }

    private fun checked(serial: Long) = synchronized(refreshes) { if (serial > checkedRefresh) checkedRefresh = serial }

    suspend fun awaitMedia() {
        do { val loading = mediaJob; loading?.join() } while (loading !== mediaJob)
    }

    suspend fun awaitVideoFrames(scene: Scene, timeMs: Int) {
        captureLock.withLock {
            try {
                withContext(dispatcher) { check(!closed) { "engine closed" }; capturing = true }
                videos?.withExact(scene, timeMs) {}
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AMVideo", "video frames are not ready at $timeMs ms", e)
            }
            finally {
                withContext(NonCancellable + dispatcher) { capturing = false; renderNow() }
                videos?.resumePreview()
            }
        }
    }

    fun holdVideo(): Job? = videos?.hold()

    fun trimMemory() {
        videos?.trim()
        handler.post { engine?.setMemoryTight(true); if (!closed && !capturing) runCatching { engine?.trim(); videos?.refresh() } }
        // Native trim drops every uploaded picture; without a reload they
        // stay missing until the scene node changes (black/banded preview
        // during playback). Invalidate, then reload the current scene's
        // media right away so pictures come back on their own.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching { media?.invalidate() }
            refreshMedia()
        }
    }

    fun releaseVideo(): Job? = videos?.release()

    fun setPlaying(value: Boolean) {
        playing = value
        app.absentmotion.media.VideoProxies.playing = value
        mediaScene?.let { videos?.update(it, requestedView?.timeMs ?: 0, value) }
    }

    internal suspend fun setVideoPicture(uri: String, buffer: HardwareBuffer, layerId: Long,
                                         exact: Boolean, standard: Int, range: Int, crop: Rect, accept: () -> Boolean): Boolean = withContext(dispatcher) {
        if (closed || (!exact && capturing) || !accept()) return@withContext false
        engine().setPicture(uri, buffer, layerId, standard = standard, range = range, crop = crop).also { if (it && !exact && !playing) engine().forgetHeld() }
    }

    internal suspend fun setVideoFrame(uri: String, buffer: HardwareBuffer, layerId: Long, pts: Long, standard: Int = 0, range: Int = 0, crop: Rect? = null): Boolean = withContext(dispatcher) {
        !closed && engine().setVideoFrame(uri, layerId, pts, buffer, standard, range, crop)
    }

    internal suspend fun interpolateVideo(uri: String, layerId: Long, frames: LongArray, t: Float, mode: Int, soft: Boolean, blur: Float,
                                          params: FloatArray, made: android.graphics.Bitmap? = null): Boolean = withContext(dispatcher) {
        !closed && engine().interpolateVideo(uri, layerId, frames, t, mode, soft, blur, params, made)
    }

    internal suspend fun moshStart(uri: String, layerId: Long, pts: LongArray, mosh: FloatArray, flow: FloatArray, exact: Boolean): Int = withContext(dispatcher) {
        if (closed || (!exact && capturing)) return@withContext -1
        engine().moshStart(uri, layerId, pts, mosh, flow).also { if (it == pts.size && !exact) renderNow() }
    }

    internal suspend fun moshFrame(uri: String, buffer: HardwareBuffer, layerId: Long, step: Int, last: Boolean, exact: Boolean,
                                   standard: Int, range: Int, crop: Rect, accept: () -> Boolean): Boolean = withContext(dispatcher) {
        if (closed || (!exact && capturing) || !accept()) return@withContext false
        engine().moshFrame(uri, layerId, step, buffer, standard, range, crop).also { if (it && last && !exact) renderNow() }
    }

    internal suspend fun videoTrail(uri: String, layerId: Long, shown: Long, tags: LongArray, step: Float, exact: Boolean): LongArray = withContext(dispatcher) {
        if (closed || (!exact && capturing)) LongArray(0) else engine().videoTrail(uri, layerId, shown, tags, step)
    }

    internal suspend fun videoTrailFrame(uri: String, buffer: HardwareBuffer, layerId: Long, tag: Long, exact: Boolean,
                                         standard: Int, range: Int, crop: Rect, accept: () -> Boolean): Boolean = withContext(dispatcher) {
        if (closed || (!exact && capturing) || !accept()) return@withContext false
        engine().videoTrailFrame(uri, layerId, tag, buffer, standard, range, crop)
    }

    suspend fun maxPictureSize(): Int = withContext(dispatcher) { if (closed) 1 else engine().maxPictureSize }

    suspend fun setPicture(uri: String, bitmap: Bitmap?, layerId: Long = 0): Boolean = withContext(dispatcher) {
        if (closed) return@withContext false
        engine().setPicture(uri, bitmap, layerId).also { set ->
            if (bitmap == null) pictureLoads.removed(uri) else if (set && pictureLoads.installed(uri)) pictureRevision.update { it + 1 }
            renderNow()
        }
    }

    suspend fun setModel(uri: String, mesh: Mesh?, textures: List<Bitmap?>): Boolean = withContext(dispatcher) {
        if (closed) return@withContext false
        val engine = engine()
        textures.forEachIndexed { k, bitmap -> engine.setPicture("$uri#$k", bitmap) }
        engine.setModel(uri, mesh).also { if (mesh != null) { engine.forgetHeld(); pictureRevision.update { it + 1 } }; renderNow() }
    }

    suspend fun setPicture(uri: String, buffer: HardwareBuffer, layerId: Long = 0, opaque: Boolean = true): Boolean = withContext(dispatcher) {
        if (closed) return@withContext false
        engine().setPicture(uri, buffer, layerId, opaque).also { pictureRevision.update { it + 1 }; renderNow() }
    }

    fun setView(view: PreviewView): Long {
        requestedView = view
        synchronized(shown) { shown.lastOrNull()?.view = view }
        mediaScene?.let { videos?.update(it, view.timeMs, playing) }
        val serial = viewSerial.incrementAndGet()
        pendingView.set(view to serial)
        requestedFlow.value = serial to view
        requestRender()
        return serial
    }

    fun restart() {
        handler.post {
            if (closed) return@post
            simulateGpuLoss = true
            runCatching { engine() }.onFailure { Log.e("AMEngine", "the engine could not restart", it) }
            renderNow()
        }
    }

    private fun requestRender() {
        if (closed || !renderPosted.compareAndSet(false, true)) return
        lastRequestNs = System.nanoTime()
        if (!handler.post {
            renderPosted.set(false)
            renderNow()
        }) renderPosted.set(false)
    }

    internal fun videoFrameReady() = requestRender()

    private fun applyPending() {
        if (closed || capturing) return
        pendingView.getAndSet(null)?.let { (next, serial) -> view = next; shownSerial = serial }
        try {
            view?.let { engine().setCameraView(it.camera); engine().setAccurateBlur(it.accurateBlur) }
            pendingScene.take(scene)?.let { setEngineScene(it) }
            prepareTextTime(view?.timeMs ?: 0)
        } catch (e: IllegalArgumentException) {
            Log.e("AMEngine", "scene rejected", e)
        }
    }

    private var animatedText = false
    private var textTime = Int.MIN_VALUE

    private var installed: app.absentmotion.model.XmlNode? = null

    private fun setEngineScene(document: Scene, timeMs: Int = view?.timeMs ?: 0, keepHeld: Boolean = false) {
        val native = engine()
        val prepared = fonts?.prepareText(document, timeMs) ?: document.node
        if (prepared !== installed) {
            loadSceneEffects(native, prepared)
            native.setScene(prepared, gpuCache, keepHeld)
            installed = prepared
            // Preload/warmup: one tiny render compiles every shader in the
            // scene graph now, so the first preview frames and effect
            // switches don't hitch on shader compilation.
            if (!capturing) {
                warmingUp = true
                try { runCatching { native.previewStill(0.0, 16, 16, false) } }
                finally { warmingUp = false; lastRenderDoneNs = System.nanoTime() }
            }
        } else if (!keepHeld) native.forgetHeld()
        rememberScene(document, timeMs)
    }

    private fun rememberScene(document: Scene?, timeMs: Int) {
        if (scene?.node !== document?.node) animatedText = document?.node?.let(::animatesTextSpacing) == true
        scene = document
        textTime = timeMs
    }

    private fun restoreScene(document: Scene?) {
        if (closed) return
        if (engine?.failed == true) rememberScene(document, view?.timeMs ?: 0)
        else document?.let { setEngineScene(it) }
    }

    private fun prepareTextTime(timeMs: Int) {
        if (animatedText && textTime != timeMs) scene?.let { setEngineScene(it, timeMs, keepHeld = true) }
    }

    private fun pauseWatch() {
        if (gpuCheck?.pause() == true) watchPaused = true
    }

    private fun surviveLater() {
        handler.postDelayed({ if (engine?.failed != true && watchedFrames < 0) gpuCheck?.survived() }, SURVIVE_MS)
    }

    private fun closeWatchLater() {
        handler.postDelayed({ if (watchedFrames > 0 && !watchPaused && engine?.failed != true) { watchedFrames = -1; gpuCheck?.survived() } }, SURVIVE_MS)
    }

    private fun renderNow() {
        if (closed || capturing) return
        if (mediaJob?.isActive == true) return pauseWatch()
        try {
            applyPending()
            val v = view ?: return
            val exact = mediaScene?.let { videos?.previewReady(it, v.timeMs, playing) } != false
            if (!exact && mediaScene?.let { videos?.previewShown(it, v.timeMs, playing) } == false) return pauseWatch()
            if (target != 0L) {
                val native = engine()
                if (watchPaused) {
                    watchPaused = false
                    if (watchedFrames >= 0) { gpuCheck?.trying(native.openGl); closeWatchLater() }
                }
                val started = System.nanoTime()
                val targetWidth = synchronized(shown) { shown.lastOrNull { it.surface === surface }?.surfaceWidth ?: 0 }
                val fix = previewScaleFix(v.surfaceWidth, v.divisor, targetWidth).let { if (it != 1f && native.openGl) 1f else it }
                val renderView = if (fix == 1f) v else v.copy(scale = v.scale * fix, dx = v.dx * fix, dy = v.dy * fix, refPx = v.refPx * fix)
                if (target != 0L && native.renderScene(target, renderView.timeMs.toDouble(), renderView.scale, renderView.dx, renderView.dy, background, renderView.selectedId, renderView.handles, renderView) != 0) {
                    Log.e("AMEngine", "preview rendering failed")
                } else {
                    if (watchedFrames >= 0 && ++watchedFrames >= GOOD_FRAMES) {
                        watchedFrames = -1
                        gpuCheck?.survived()
                    }
                    val renderMs = (System.nanoTime() - started) / 1e6f
                    renderEmaMs = if (renderEmaMs == 0f) renderMs else renderEmaMs * 0.8f + renderMs * 0.2f
                    val node = mediaScene?.node
                    if (node != null && node !== firstFrameNode) {
                        firstFrameNode = node
                        app.absentmotion.library.CrashLogs.note("first frame ${renderMs.toInt()}ms (ema ${renderEmaMs.toInt()}ms) for ${mediaScene?.width}x${mediaScene?.height} project")
                    }
                    if (RenderStats.recording) RenderStats.add(renderMs.toDouble(), v.timeMs)
                    renders++
                    rendersSinceRecover++
                    lastRenderDoneNs = System.nanoTime()
                    if (presentedTo.value !== surface) presentedTo.value = surface
                    if (exact) renderedView.value = RenderedView(shownSerial, v.timeMs)
                }
            }
        } catch (e: Exception) {
            if (!closed) Log.e("AMEngine", "preview rendering failed", e)
        }
        if (!closed && (lost || engine?.failed == true)) {
            handler.removeCallbacks(retryRender)
            handler.postDelayed(retryRender, GPU_RETRY_MS)
        }
    }

    suspend fun capturePreviewFrame(document: Scene, timeMs: Int, width: Int, height: Int, accurateBlur: Boolean,
                                    accept: () -> Boolean, samplesDivisor: Int = 1): ByteArray? {
        if (closed || playing || mediaJob?.isActive == true || fontJob?.isActive == true || !accept() || !captureLock.tryLock()) return null
        try {
            return withContext(dispatcher) {
                if (closed || capturing || playing || target == 0L || mediaScene != document || !accept()) return@withContext null
                applyPending()
                if (videos?.previewReady(document, timeMs, false) == false) return@withContext null
                capturing = true
                try {
                    prepareTextTime(timeMs)
                    val started = System.nanoTime()
                    engine().setPreviewDivisor(samplesDivisor)
                    engine().previewStill(timeMs.toDouble(), width, height, accurateBlur).also { lastStillMs = (System.nanoTime() - started) / 1e6; lastRenderDoneNs = System.nanoTime(); rendersSinceRecover++ }
                } finally {
                    capturing = false
                    runCatching { engine().setPreviewDivisor(1) }
                    prepareTextTime(requestedView?.timeMs ?: 0)
                }
            }
        } finally {
            captureLock.unlock()
        }
    }

    suspend fun layerQuad(layerId: Long, timeMs: Int): FloatArray? = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            prepareTextTime(timeMs)
            engine().layerQuad(layerId, timeMs.toDouble())
        }
    } }

    suspend fun propertyNumbers(layerId: Long, effect: Int, name: String, timeMs: Int): FloatArray? = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            engine().propertyNumbers(layerId, effect, name, timeMs.toDouble())
        }
    } }

    suspend fun layerMatrix(layerId: Long, timeMs: Int): FloatArray? = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            prepareTextTime(timeMs)
            engine().layerMatrix(layerId, timeMs.toDouble())
        }
    } }

    suspend fun layerBounds(layerId: Long, timeMs: Int): FloatArray? = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            prepareTextTime(timeMs)
            engine().layerBounds(layerId, timeMs.toDouble())
        }
    } }

    suspend fun modelJoints(layerId: Long, timeMs: Int): FloatArray? = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            prepareTextTime(timeMs)
            engine().modelJoints(layerId, timeMs.toDouble())
        }
    } }

    suspend fun layerOutline(layerId: Long, timeMs: Int): String? = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            prepareTextTime(timeMs)
            engine().layerOutline(layerId, timeMs.toDouble())
        }
    } }

    suspend fun hitTest(x: Float, y: Float, timeMs: Int): Long = withTimeoutOrNull(300) { captureLock.withLock {
        withContext(dispatcher) {
            applyPending()
            prepareTextTime(timeMs)
            engine().hitTest(x, y, timeMs.toDouble())
        }
    } } ?: -1L

    internal suspend fun previewForTest(width: Int, height: Int): ByteArray? = withContext(dispatcher) {
        applyPending()
        engine().still(0.0, width, height)
    }

    suspend fun stillPng(xml: String, timeMs: Int, width: Int, height: Int, file: File): Boolean =
        stillPng(withContext(Dispatchers.Default) { Scene.parse(xml) }, timeMs, width, height, file)

    suspend fun stillPng(document: Scene, timeMs: Int, width: Int, height: Int, file: File): Boolean = captureLock.withLock {
        awaitMedia()
        fontJob?.join()
        catalogComplete.await()
        fonts?.let { library -> document.fontNames().forEach { library.resolve(it) } }
        var shown: Scene? = null
        try {
            media?.pinned = document
            media?.prepare(document)
            withContext(dispatcher) {
                check(!closed) { "engine closed" }
                applyPending()
                shown = scene
                capturing = true
                setEngineScene(document, timeMs)
            }
            suspend fun draw(): Boolean = withContext(dispatcher) {
                val start = System.nanoTime()
                engine().setPreviewDivisor(1)
                val pixels = engine().still(timeMs.toDouble(), width, height)
                lastStillMs = (System.nanoTime() - start) / 1e6
                pixels != null && writePng(pixels, width, height, file)
            }
            videos?.withExact(document, timeMs) { draw() } ?: draw()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("AMVideo", "Cannot capture exact video still", e)
            false
        } finally {
            media?.pinned = null
            try {
                withContext(NonCancellable + dispatcher) {
                    try { restoreScene(shown) }
                    finally { capturing = false }
                }
            } finally {
                videos?.resumePreview()
                requestRender()
            }
        }
    }

    inner class ExportSession internal constructor(private val document: Scene, private val smoothing: Smoothing, private val fps: Int) {
        suspend fun still(timeMs: Int, width: Int, height: Int): ByteArray? =
            atFrame(document, timeMs, smoothing, fps) { engine().still(timeMs.toDouble(), width, height) }

        suspend fun previewStill(timeMs: Int, width: Int, height: Int, accurateBlur: Boolean): ByteArray? =
            atFrame(document, timeMs, smoothing, fps) { engine().previewStill(timeMs.toDouble(), width, height, accurateBlur) }

        suspend fun attach(surface: Surface): Long = withContext(dispatcher) { engine().attach(surface, forEncoder = true) }

        suspend fun detach(target: Long) = withContext(NonCancellable + dispatcher) { engine?.detach(target) }

        suspend fun render(target: Long, timeMs: Int, presentTimeNs: Long): Boolean =
            atFrame(document, timeMs, smoothing, fps) { engine().renderFrame(target, timeMs.toDouble(), 0xFF000000.toInt(), presentTimeNs) == 0 }

        suspend fun stampsPresentTime(): Boolean = withContext(dispatcher) { engine().displayTiming }

        suspend fun openGl(): Boolean = withContext(dispatcher) { engine().openGl }

        suspend fun renderInto(buffer: HardwareBuffer, timeMs: Int): Boolean =
            atFrame(document, timeMs, smoothing, fps) { engine().renderBuffer(buffer, timeMs.toDouble(), 0xFF000000.toInt()) == 0 }

        suspend fun releaseBuffers() = withContext(NonCancellable + dispatcher) { engine?.releaseBuffers() }
    }

    private suspend fun <T> atFrame(document: Scene, timeMs: Int, smoothing: Smoothing, fps: Int, draw: () -> T): T {
        suspend fun run() = withContext(dispatcher) { prepareTextTime(timeMs); draw() }
        return if (videos != null) videos.withExact(document, timeMs, smoothing, fps) { run() } else run()
    }

    suspend fun <T> exportSession(xml: String, smoothing: Smoothing = Smoothing(), fps: Int = 0,
                                  block: suspend ExportSession.() -> T): T =
        exportSession(withContext(Dispatchers.Default) { Scene.parse(xml) }, smoothing, fps, block = block)

    suspend fun <T> exportSession(document: Scene, smoothing: Smoothing = Smoothing(), fps: Int = 0, fullQuality: Boolean = false,
                                  block: suspend ExportSession.() -> T): T = captureLock.withLock {
        val exportStarted = System.nanoTime()
        app.absentmotion.library.CrashLogs.note("export started ${document.width}x${document.height}, ${document.fps} fps, fullQuality=$fullQuality, ${document.layers.size} layers")
        awaitMedia()
        fontJob?.join()
        catalogComplete.await()
        fonts?.let { library -> document.fontNames().forEach { library.resolve(it) } }
        var shown: Scene? = null
        var swapped = false
        var held: Job? = null
        try {
            withContext(dispatcher) { capturing = true }
            held = videos?.hold()
            held?.join()
            media?.pinned = document
            media?.fullQuality = fullQuality
            media?.prepare(document)
            videos?.suspendPreview()
            withContext(dispatcher) {
                check(!closed) { "engine closed" }
                applyPending()
                shown = scene
                capturing = true
                swapped = true
                setEngineScene(document, 0)
            }
            ExportSession(document, smoothing, fps).block()
        } finally {
            app.absentmotion.library.CrashLogs.note("export ended in ${(System.nanoTime() - exportStarted) / 1_000_000}ms (fullQuality=$fullQuality)")
            if (held != null) videos?.release()
            media?.fullQuality = false
            media?.pinned = null
            var noPreview = true
            try {
                withContext(NonCancellable + dispatcher) {
                    try { if (swapped) restoreScene(shown) }
                    finally { capturing = false; noPreview = target == 0L }
                }
            } finally {
                if (noPreview) videos?.suspendPreview()
                else mediaScene?.let { videos?.update(it, requestedView?.timeMs ?: 0, playing) }
                withContext(NonCancellable) { videos?.settle()?.join() }
                requestRender()
            }
        }
    }

    suspend fun shapeIcon(xml: String, size: Int, color: Int): Bitmap? {
        awaitMedia()
        fontJob?.join()
        media?.prepare(Scene.parse(xml))
        return withContext(dispatcher) {
            applyPending()
            engine().shapeIcon(fonts?.prepareText(xml) ?: xml, size, color)?.let { pixels ->
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(pixels)) }
            }
        }
    }

    private fun writePng(pixels: ByteArray, width: Int, height: Int, file: File): Boolean {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.isPremultiplied = false
        try {
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            return file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }

    suspend fun timing(): String = withContext(dispatcher) { if (!closed && target != 0L && engine?.failed != true) engine().timing(target) else "{}" }

    @Synchronized fun close() {
        if (closed) return
        closed = true
        watchdogHandler.removeCallbacks(watchdog)
        watchdogThread.quitSafely()
        if (playing) app.absentmotion.media.VideoProxies.playing = false
        audio?.close()
        mediaJob?.cancel()
        mediaScope.launch {
            try { videos?.close() }
            finally {
                handler.post {
                    try {
                        val previous = target
                        target = 0L
                        if (previous != 0L) engine?.detach(previous)
                    } finally {
                        try { engine?.close() }
                        finally { engine = null; gpuCheck?.close(); thread.quitSafely() }
                    }
                }
                mediaScope.cancel()
            }
        }
    }
}

private val instances = java.util.concurrent.atomic.AtomicLong()

private const val GPU_RETRY_MS = 1000L
private const val SURVIVE_MS = 8000L
private const val GOOD_FRAMES = 3

internal class PendingScene<T> {
    private val next = AtomicReference<T?>(null)
    private val fonts = AtomicBoolean(false)

    fun set(scene: T) = next.set(scene)

    fun fontsChanged() = fonts.set(true)

    fun take(shown: T?): T? {
        val again = fonts.getAndSet(false)
        return next.getAndSet(null) ?: shown.takeIf { again }
    }
}

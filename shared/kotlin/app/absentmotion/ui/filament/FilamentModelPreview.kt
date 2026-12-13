package app.absentmotion.ui.filament

import android.content.Context
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.absentmotion.media.modelFiles
import app.absentmotion.model.Layer
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.SwapChainFlags
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.ChoreographerHelper
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.tan

/**
 * Filament-rendered preview of a model layer. It only starts when the
 * graphics setting enables it; every native call is guarded so a device
 * without Filament support simply shows nothing instead of crashing.
 */
@Composable
internal fun FilamentModelPreview(layer: Layer, modifier: Modifier = Modifier) {
    val src = layer.node["src"] ?: return
    AndroidView(
        factory = { context -> FilamentModelView(context) },
        update = { view -> view.show(src) },
        onRelease = { view -> view.release() },
        modifier = modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(10.dp)),
    )
}

private class FilamentModelView(context: Context) : SurfaceView(context), UiHelper.RendererCallback {
    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val displayHelper = DisplayHelper(context)
    private val frames = Frames()
    private val loaderThread = Executors.newSingleThreadExecutor()

    private var engine: Engine? = null
    private var renderer: Renderer? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var camera: Camera? = null
    private var swapChain: SwapChain? = null
    private var loader: AssetLoader? = null
    private var materials: UbershaderProvider? = null
    private var resources: ResourceLoader? = null
    private var asset: FilamentAsset? = null
    private var light = 0
    private var src: String? = null
    private var surfaceReady = false
    private var released = false

    init {
        uiHelper.renderCallback = this
        uiHelper.attachTo(this)
        runCatching { start() }.onFailure { Log.w("AMFilament", "preview unavailable", it) }
    }

    private fun start() {
        Filament.init()
        val engine = Engine.Builder().build()
        this.engine = engine
        val renderer = engine.createRenderer()
        this.renderer = renderer
        frames.setRenderer(renderer)
        scene = engine.createScene().also { s ->
            s.skybox = Skybox.Builder().color(0.09f, 0.10f, 0.12f, 1f).build(engine)
        }
        camera = engine.createCamera(engine.entityManager.create()).also { c ->
            c.setExposure(16f, 1f / 125f, 100f)
            c.setProjection(55.0, 1.0, 0.1, 1000.0, Camera.Fov.VERTICAL)
        }
        view = engine.createView().also { v ->
            v.camera = camera
            v.scene = scene
            v.isPostProcessingEnabled = false
        }
        val materials = UbershaderProvider(engine)
        this.materials = materials
        loader = AssetLoader(engine, materials, EntityManager.get())
        resources = ResourceLoader(engine)
        light = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, 1f, 1f).intensity(90000f).direction(-0.4f, -1f, -0.6f)
            .build(engine, light)
        scene?.addEntity(light)
    }

    /** Points the preview at a model media URI. */
    fun show(uri: String) {
        if (released || uri == src) return
        src = uri
        if (surfaceReady) load(uri)
    }

    private fun load(uri: String) {
        loaderThread.execute {
            val data = runCatching { modelFiles(context.contentResolver, uri) }.getOrNull()
            post { if (!released && uri == src) build(data) }
        }
    }

    private fun build(data: Pair<ByteArray, (String) -> ByteArray?>?) {
        val (bytes, open) = data ?: return
        val engine = engine ?: return
        val loader = loader ?: return
        dropAsset()
        val asset = runCatching { loader.createAsset(ByteBuffer.wrap(bytes)) }.getOrNull() ?: return
        resources?.let { resources ->
            for (name in asset.resourceUris) open(name)?.let { resources.addResourceData(name, ByteBuffer.wrap(it)) }
            resources.loadResources(asset)
        }
        asset.releaseSourceData()
        scene?.addEntities(asset.entities)
        this.asset = asset
        frameAsset(asset)
        engine.flush()
    }

    private fun frameAsset(asset: FilamentAsset) {
        val box = asset.boundingBox
        val center = box.center
        val half = box.halfExtent
        val radius = maxOf(half[0], half[1], half[2]).coerceAtLeast(0.01f)
        val distance = radius / tan(Math.toRadians(27.5)).toFloat() * 1.4f
        val cx = center[0].toDouble()
        val cy = center[1].toDouble()
        val cz = center[2].toDouble()
        val d = distance.toDouble()
        camera?.lookAt(cx + d * 0.35, cy + d * 0.2, cz + d, cx, cy, cz, 0.0, 1.0, 0.0)
    }

    private fun dropAsset() {
        val asset = asset ?: return
        scene?.removeEntities(asset.entities)
        loader?.destroyAsset(asset)
        this.asset = null
    }

    fun release() {
        if (released) return
        released = true
        frames.remove()
        loaderThread.shutdownNow()
        dropAsset()
        loader?.destroy()
        loader = null
        materials?.destroy()
        materials = null
        resources?.destroy()
        resources = null
        uiHelper.detach()
        swapChain = null
        engine?.destroy()
        engine = null
    }

    override fun onNativeWindowChanged(surface: Surface) {
        if (released) return
        val engine = engine ?: return
        swapChain?.let { engine.destroySwapChain(it) }
        var flags = uiHelper.swapChainFlags
        if (SwapChain.isSRGBSwapChainSupported(engine)) flags = flags or SwapChainFlags.CONFIG_SRGB_COLORSPACE
        swapChain = runCatching { engine.createSwapChain(surface, flags) }.getOrNull()
        renderer?.let { displayHelper.attach(it, display) }
        surfaceReady = true
        frames.post()
        src?.let { load(it) }
    }

    override fun onDetachedFromSurface() {
        if (released) return
        frames.remove()
        displayHelper.detach()
        surfaceReady = false
        swapChain?.let { chain ->
            engine?.let { engine ->
                engine.destroySwapChain(chain)
                engine.flushAndWait()
            }
        }
        swapChain = null
    }

    override fun onResized(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        view?.viewport = Viewport(0, 0, width, height)
        camera?.setProjection(55.0, width.toDouble() / height, 0.1, 1000.0, Camera.Fov.VERTICAL)
        asset?.let { frameAsset(it) }
        engine?.flushAndWait()
    }

    private inner class Frames : ChoreographerHelper() {
        override fun onFrame(frameTimeNanos: Long) {
            val chain = swapChain ?: return
            val renderer = renderer ?: return
            val view = view ?: return
            if (!uiHelper.isReadyToRender) return
            if (renderer.beginFrame(chain, frameTimeNanos)) {
                renderer.render(view)
                renderer.endFrame()
            }
        }
    }
}

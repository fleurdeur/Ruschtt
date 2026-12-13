package app.absentmotion.ui.home

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.editor.EditorState
import app.absentmotion.engine.EngineThread
import app.absentmotion.library.AppSettings
import app.absentmotion.library.ProjectSaver
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.Recovery
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.sceneOf
import app.absentmotion.shapeLayer
import app.absentmotion.ui.editor.TimelineDeckContent
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Palette
import app.absentmotion.ui.theme.UiFontTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real app screens off-device (Robolectric + native graphics)
 * and writes PNGs for the README/docs. Run with:
 *   RUSCHTT_SCREENSHOT_DIR=<output dir> ./gradlew :app:testFossDebugUnitTest --tests "*ScreenshotRenderTest*"
 * The editor screen is not covered: it needs the native ARM engine, which
 * cannot run on a desktop JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenshotRenderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Am.palette = Palette.Ruschtt
    }

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun settings() = AppSettings(appContext())

    private fun seedProjects(store: ProjectStore) {
        store.create(Scene.create("Neon Intro", 1080, 1920, 30, 0))
        store.create(Scene.create("Beat Edit", 1920, 1080, 30, 0))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun save(name: String) {
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getenv("RUSCHTT_SCREENSHOT_DIR") ?: "docs/screenshots")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("saved $name ${bitmap.width}x${bitmap.height}")
    }

    @Test
    fun homePhone() {
        val store = ProjectStore(appContext())
        seedProjects(store)
        composeRule.setContent {
            UiFontTheme(null) {
                HomeScreen(store = store, settings = settings(), onOpen = {})
            }
        }
        Thread.sleep(600)
        save("home")
    }

    @Test
    fun communityFeed() {
        composeRule.setContent {
            UiFontTheme(null) {
                SchnittSocialScreen(onImportFile = {})
            }
        }
        // Wait (best effort) for the first real posts to arrive.
        runCatching {
            composeRule.waitUntil(20_000) {
                composeRule.onAllNodesWithText("@", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        Thread.sleep(2_000)
        save("community")
    }

    @Test
    fun settingsPage() {
        composeRule.setContent {
            UiFontTheme(null) {
                SettingsPage(settings = settings(), onRestored = {}, onClose = {})
            }
        }
        Thread.sleep(400)
        save("settings")
    }

    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    @Test
    fun homeWide() {
        val store = ProjectStore(appContext())
        seedProjects(store)
        composeRule.setContent {
            UiFontTheme(null) {
                DeskHome(
                    store = store,
                    settings = settings(),
                    onOpen = {},
                    onExport = {},
                    imported = emptyList(),
                    onImportShown = {},
                    onImportFiles = {},
                    onHomeImport = { _, _ -> emptyList() },
                    onTemplate = {},
                    onTemplateProject = {},
                    onHistory = {},
                    onSettings = {},
                    changes = 0,
                    newTick = 0,
                )
            }
        }
        Thread.sleep(600)
        save("home-wide")
    }

    /** Builds a real EditorState over a small scene so the timeline deck
     *  (Color/Audio panels) composes off-device. The native preview surface
     *  is never touched: panels only read the catalog and the scene model. */
    private fun deckState(deck: Int): EditorState {
        val context = appContext()
        val store = ProjectStore(context)
        val settings = settings()
        settings.timelineDeckSwitch = true
        val engine = EngineThread(
            background = Am.PreviewBg.toArgb(),
            context = context.applicationContext,
        )
        val until = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < until &&
            engine.effects.value.definitions.none { it.key == "curves" }
        ) {
            Thread.sleep(200)
        }
        val catalog = EffectCatalog.parse { File("../shared/assets/effects", it).inputStream() }
        fun fx(key: String) = catalog.definitions.first { it.key == key }.instance()
        val layer = shapeLayer(
            kind = "shape",
            attrs = mapOf("label" to "Portrait"),
            children = listOf(fx("colorwheels"), fx("curves"), fx("qualifier"), fx("filmlook")),
            id = 7, start = 0, end = 3000,
        )
        val audio = shapeLayer(
            kind = "audio",
            attrs = mapOf("label" to "Voiceover"),
            children = listOf(XmlNode("gain", mapOf("value" to "0.8"))),
            id = 9, start = 0, end = 3000,
        )
        val scene = sceneOf(layer.node, audio.node, width = 1080, height = 1920, fps = 30)
        val saver = ProjectSaver(
            "shots", store, Recovery(File(context.cacheDir, "recovery-shots").apply { mkdirs() }),
            failed = {},
        )
        val state = EditorState(
            projectId = "shots",
            initial = scene,
            store = store,
            engine = engine,
            settings = settings,
            saver = saver,
            // lookOnly: never bind the scene to the native engine (no .so off-device).
            lookOnly = true,
        )
        state.selectedId = if (deck == 2) 9L else 7L
        state.timelineDeck = deck
        return state
    }

    private fun deckShot(deck: Int, name: String) {
        val state = deckState(deck)
        composeRule.setContent {
            UiFontTheme(null) {
                TimelineDeckContent(state) {
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier.fillMaxSize()
                            .background(androidx.compose.ui.graphics.Color(0xFF101210)),
                    )
                }
            }
        }
        Thread.sleep(900)
        save(name)
    }

    @Config(qualifiers = "w411dp-h520dp-xhdpi")
    @Test
    fun colorDeck() = deckShot(1, "color-deck")

    @Config(qualifiers = "w411dp-h720dp-xhdpi")
    @Test
    fun audioDeck() = deckShot(2, "audio-deck")

    @Config(qualifiers = "w891dp-h411dp-xhdpi")
    @Test
    fun colorDeckLandscape() = deckShot(1, "color-deck-land")

    @Config(qualifiers = "w891dp-h411dp-xhdpi")
    @Test
    fun audioDeckLandscape() = deckShot(2, "audio-deck-land")

    @Config(qualifiers = "w411dp-h640dp-xhdpi")
    @Test
    fun tiktokTool() {
        composeRule.setContent {
            UiFontTheme(null) {
                TikTokScreen(onClose = {}, onImportXml = {})
            }
        }
        Thread.sleep(800)
        save("tiktok-tool")
    }

    @Test
    fun settingsDiscord() {
        composeRule.setContent {
            UiFontTheme(null) {
                SettingsPage(settings = settings(), onRestored = {}, onClose = {})
            }
        }
        Thread.sleep(600)
        // Best effort: open the Editor section and scroll to the Discord rows
        // so the preview card (and its launcher icon) is in frame.
        runCatching { composeRule.onNodeWithText("Editor", substring = true).performClick() }
        Thread.sleep(500)
        runCatching {
            composeRule.onRoot().performScrollToNode(hasText("Discord", substring = true))
        }
        Thread.sleep(500)
        save("settings-discord")
    }
}

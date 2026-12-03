package studio.tamil.voice

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import studio.tamil.voice.data.*
import studio.tamil.voice.domain.Mode
import studio.tamil.voice.speech.*

@RunWith(AndroidJUnit4::class)
class StudioFlowTest {
    @get:org.junit.Rule val ui = createEmptyComposeRule()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: StudioViewModel
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val ctx
        get() = instrumentation.targetContext

    private var originalEngine = ""

    private fun shell(s: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(s)
            )
            .bufferedReader()
            .use { it.readText().trim() }

    @Before
    fun start() {
        originalEngine = shell("settings get secure tts_default_synth")
        shell("settings put secure tts_default_synth " + instrumentation.context.packageName)
        runBlocking {
            StudioPrefs(ctx)
                .setAll(
                    mapOf(
                        "setupSeen" to "true",
                        "theme" to "light",
                        "appLang" to "en",
                        "draft" to "",
                        "mode" to "Offline",
                        "endpoint" to "",
                        "autosave" to "false",
                        "active" to "",
                    )
                )
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { vm = ViewModelProvider(it)[StudioViewModel::class.java] }
        ui.waitUntil(30000) { !vm.catalog.value.busy }
    }

    @After
    fun finish() {
        scenario.close()
        if (originalEngine == "null" || originalEngine.isEmpty())
            shell("settings delete secure tts_default_synth")
        else shell("settings put secure tts_default_synth " + originalEngine)
    }

    private fun tap(text: String) {
        val item = ui.onAllNodesWithText(text).onLast()
        runCatching { item.performScrollTo() }
        item.performClick()
    }

    @Test
    fun editSaveSearchAndDelete() {
        ui.onNodeWithTag("script").performTextReplacement("தமிழ் திட்டம்")
        ui.onNodeWithTag("script").assert(hasSetTextAction())
        tap("Save project")
        ui.waitUntil(10000) { vm.projects.value.any { it.title == "தமிழ் திட்டம்" } }
        tap("Projects")
        ui.onAllNodesWithText("தமிழ் திட்டம்").onFirst().assertExists()
        val ids = vm.projects.value.filter { it.title == "தமிழ் திட்டம்" }.map { it.id }
        vm.delete(ids)
        ui.waitUntil(10000) { vm.projects.value.none { it.id in ids } }
    }

    @Test
    fun toggleThemeAndTamilUi() {
        tap("Settings")
        tap("Dark")
        ui.waitUntil(10000) { vm.settings.value["theme"] == "dark" }
        tap("தமிழ்")
        ui.onNodeWithText("அமைப்புகள்", useUnmergedTree = true).let {
            ui.onAllNodesWithText("அமைப்புகள்").onFirst().assertExists()
        }
    }

    @Test
    fun selectOfflineVoiceGeneratePlayAndOpenExporter() {
        ui.onNodeWithTag("script").performTextReplacement("வணக்கம். Hello.")
        tap("Voices")
        ui.waitUntil(30000) { vm.catalog.value.voices.any { it.id == "ta-IN" } }
        ui.onAllNodesWithText("Select").onFirst().performClick()
        ui.onNodeWithTag("generate").assertIsEnabled().performClick()
        ui.waitUntil(90000) {
            vm.projects.value.any { it.id == vm.active.value && it.status == Status.Ready }
        }
        val project = vm.projects.value.first { it.id == vm.active.value }
        val f = File(audioDir(ctx), project.path)
        assertTrue(f.isFile)
        assertTrue(f.length() > 44)
        assertTrue(project.duration > 0)
        tap("Play")
        ui.onNodeWithContentDescription("Seek playback").assertExists()
        tap("Export WAV")
        ui.waitUntil(15000) {
            shell("dumpsys activity activities").lineSequence().any {
                ("mResumedActivity" in it || "topResumedActivity" in it) &&
                    "documentsui" in it.lowercase()
            }
        }
        shell("input keyevent 4")
    }

    @Test
    fun auditionKeepsSelectedVoiceAndProject() {
        tap("Voices")
        ui.waitUntil(30000) { vm.catalog.value.voices.isNotEmpty() }
        val selected = vm.editor.value.voiceId
        val active = vm.active.value
        val projects = vm.projects.value.map { it.id }
        tap("Play sample")
        ui.waitUntil(20000) {
            ctx.cacheDir.listFiles()?.any { it.name.startsWith("audition-") && it.length() > 44 } == true
        }
        assertEquals(selected, vm.editor.value.voiceId)
        assertEquals(active, vm.active.value)
        assertEquals(projects, vm.projects.value.map { it.id })
        ui.onAllNodesWithText("Select").onFirst().assertExists()
    }

    @Test
    fun onlineDemoFollowsGenerationWorkflow() {
        tap("Online AI")
        ui.onNodeWithTag("script").performTextReplacement("Welcome to the studio.")
        ui.waitUntil(30000) {
            vm.editor.value.mode == Mode.Online &&
                vm.catalog.value.provider == "demo" &&
                vm.catalog.value.voices.isNotEmpty()
        }
        ui.onNodeWithTag("generate").performClick()
        ui.waitUntil(90000) {
            vm.projects.value.any {
                it.id == vm.active.value && it.provider == "demo" && it.status == Status.Ready
            }
        }
    }
}

package studio.tamil.voice.ui

import android.content.*
import android.content.res.Configuration
import android.content.res.Resources
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import java.util.Locale
import studio.tamil.voice.*
import studio.tamil.voice.R
import studio.tamil.voice.domain.*
import studio.tamil.voice.speech.GEMINI
import studio.tamil.voice.speech.ELEVEN
import studio.tamil.voice.speech.onlineVoice
import studio.tamil.voice.speech.proxyAddress

val LocalStrings = staticCompositionLocalOf<Resources> { error("No resources") }

@Composable fun tr(id: Int) = LocalStrings.current.getString(id)

fun label(key: String) =
    when (key) {
        "offline" -> R.string.offline_label
        "demo" -> R.string.demo_label
        "proxy" -> R.string.proxy_label
        "replica_queued" -> R.string.replica_queued
        GEMINI -> R.string.gemini_direct
        ELEVEN -> R.string.eleven_label
        "provider_key" -> R.string.provider_key
        "provider_access" -> R.string.provider_access
        "gemini_request_rejected" -> R.string.gemini_request_rejected
        "gemini_model_unavailable" -> R.string.gemini_model_unavailable
        "gemini_no_audio" -> R.string.gemini_no_audio
        "provider_key_invalid" -> R.string.provider_key_invalid
        "provider_permission" -> R.string.provider_permission
        "provider_voice_unavailable" -> R.string.provider_voice_unavailable
        "provider_input" -> R.string.provider_input
        "provider_billing" -> R.string.provider_billing
        "provider_model" -> R.string.provider_model
        "clone_sample" -> R.string.clone_sample_error
        "clone_size" -> R.string.clone_size
        "clone_verify" -> R.string.clone_verify
        "clone_done" -> R.string.clone_done
        "ta" -> R.string.tamil
        "en" -> R.string.english
        "mixed" -> R.string.mixed
        "draft" -> R.string.draft
        "processing" -> R.string.replica_processing
        "deleting" -> R.string.replica_deleting
        "disabled" -> R.string.replica_inactive
        "ready" -> R.string.ready
        "queued" -> R.string.queued
        "cancelled" -> R.string.cancelled
        "failed" -> R.string.failed
        "missing_engine" -> R.string.missing_engine
        "missing_voice" -> R.string.missing_voice
        "network" -> R.string.network
        "empty" -> R.string.empty
        "saved" -> R.string.saved
        "cleared" -> R.string.cleared
        "text_limit" -> R.string.text_limit
        "long_mp3" -> R.string.long_mp3
        "timeout" -> R.string.timeout
        "rate" -> R.string.rate
        "auth" -> R.string.auth
        "invalid_url" -> R.string.invalid_url
        "exported" -> R.string.exported
        "io_error" -> R.string.io_error
        "audio_limit" -> R.string.audio_limit
        "unsupported_audio" -> R.string.unsupported_audio
        "provider_failed" -> R.string.provider_failed
        "tts_failed" -> R.string.tts_failed
        "consent" -> R.string.consent
        "file_limit" -> R.string.file_limit
        else -> R.string.generation_failed
    }

val warmLight =
    lightColorScheme(
        primary = Color(0xff884126),
        onPrimary = Color.White,
        primaryContainer = Color(0xffffdfc9),
        onPrimaryContainer = Color(0xff4c2516),
        secondary = Color(0xff456754),
        secondaryContainer = Color(0xffdbeade),
        onSecondaryContainer = Color(0xff213d2c),
        background = Color(0xfffaf7f2),
        surface = Color(0xfffffbf7),
        surfaceContainer = Color(0xfff3eee8),
        surfaceContainerLow = Color(0xfff7f1eb),
        onSurface = Color(0xff29251f),
        onSurfaceVariant = Color(0xff62564e),
        outline = Color(0xff8c776a),
    )
val warmDark =
    darkColorScheme(
        primary = Color(0xffffb693),
        onPrimary = Color(0xff50230f),
        primaryContainer = Color(0xff653922),
        onPrimaryContainer = Color(0xffffe0cd),
        secondary = Color(0xffa7ceb3),
        background = Color(0xff191714),
        surface = Color(0xff211e1a),
        surfaceContainer = Color(0xff302a24),
    )

@Composable
fun Header(s: String) {
    Text(s, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Sub(s: String) {
    Text(s, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Detail(s: String) {
    Text(
        s,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .48f)),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun Small(s: String, enabled: Boolean = true, click: () -> Unit) {
    TextButton(onClick = click, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(s)
    }
}

@Composable
fun Toggle(s: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Switch) { change(!on) }
            .semantics { toggleableState = androidx.compose.ui.state.ToggleableState(on) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(s, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(options: List<Pair<String, String>>, value: String, choose: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (key, title) ->
            FilterChip(
                selected = value == key,
                onClick = { choose(key) },
                label = { Text(title) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Sub(title) }
                Small(tr(R.string.close), click = onClose)
            }
            content()
        }
    }
}

@Composable
fun Mark(
    route: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Canvas(modifier.size(26.dp)) {
        val u = size.minDimension / 26f
        fun line(x: Float, y: Float, xx: Float, yy: Float) {
            drawLine(color, Offset(x * u, y * u), Offset(xx * u, yy * u), 2 * u, StrokeCap.Round)
        }
        when (route) {
            "create" ->
                listOf(4, 10, 18, 12, 6).forEachIndexed { i, h ->
                    line(3f + i * 5, 13f - h / 2, 3f + i * 5, 13f + h / 2)
                }
            "voices" -> {
                line(4f, 17f, 4f, 10f)
                line(8f, 20f, 8f, 6f)
                line(13f, 16f, 13f, 10f)
                line(18f, 21f, 18f, 5f)
                line(23f, 15f, 23f, 11f)
            }
            "projects" -> {
                line(3f, 7f, 10f, 7f)
                line(10f, 7f, 13f, 10f)
                line(13f, 10f, 23f, 10f)
                line(23f, 10f, 23f, 21f)
                line(23f, 21f, 3f, 21f)
                line(3f, 21f, 3f, 7f)
            }
            else -> {
                for (i in 0..2) {
                    val y = 5f + i * 8
                    line(3f, y, 23f, y)
                    drawCircle(color, 3 * u, Offset((if (i == 1) 16f else 9f) * u, y * u))
                }
            }
        }
    }
}

@Composable
fun Studio(vm: StudioViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val appLang = settings["appLang"] ?: "system"
    val configuration = LocalConfiguration.current
    val systemResources = LocalResources.current
    val resources =
        remember(ctx, appLang, configuration, systemResources) {
            if (appLang == "system") systemResources
            else
                ctx.createConfigurationContext(
                        Configuration(configuration).apply {
                            setLocale(Locale.forLanguageTag(appLang))
                        }
                    )
                    .resources
        }
    val dark =
        when (settings["theme"]) {
            "dark" -> true
            "light" -> false
            else -> isSystemInDarkTheme()
        }
    CompositionLocalProvider(LocalStrings provides resources) {
        MaterialTheme(colorScheme = if (dark) warmDark else warmLight) {
            val nav = rememberNavController()
            val e by vm.editor.collectAsStateWithLifecycle()
            val c by vm.catalog.collectAsStateWithLifecycle()
            val list by vm.projects.collectAsStateWithLifecycle()
            val p by vm.current.collectAsStateWithLifecycle()
            val note by vm.notice.collectAsStateWithLifecycle()
            val snackbar = remember { SnackbarHostState() }
            LaunchedEffect(note) {
                if (note.isNotEmpty()) {
                    val message = resources.getString(label(note))
                    snackbar.showSnackbar(message)
                    vm.notice.value = ""
                }
            }
            var setup by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(c.busy, settings["setupSeen"]) {
                if (!c.busy && !onlineVoice(c.provider) && "ta" !in c.installed &&
                    settings["setupSeen"] != "true") setup = true
            }
            var consent by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
            val go: (String) -> Unit = { route ->
                nav.navigate(route) {
                    popUpTo("create") { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            fun withProviderConsent(action: () -> Unit) {
                if (!onlineVoice(c.provider)) action()
                else {
                    val destination = if (c.provider == "proxy") proxyAddress(c.endpoint)
                        else resources.getString(label(c.provider))
                    consent = destination to action
                }
            }
            val render: (String?) -> Unit = { section ->
                val provider = c.provider.takeIf(::onlineVoice)
                val endpoint = c.endpoint.takeIf { provider != null }
                withProviderConsent { vm.save(true, section, endpoint, provider) }
            }
            val tabs =
                listOf(
                    "create" to R.string.create,
                    "voices" to R.string.voices,
                    "projects" to R.string.projects,
                    "settings" to R.string.settings,
                )
            val entry by nav.currentBackStackEntryAsState()
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    NavigationBar {
                        tabs.forEach { (route, name) ->
                            NavigationBarItem(
                                selected = (entry?.destination?.route ?: "create") == route,
                                onClick = { go(route) },
                                icon = { Mark(route) },
                                label = { Text(tr(name), maxLines = 1) },
                            )
                        }
                    }
                },
            ) { pad ->
                Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
                    NavHost(
                        nav,
                        startDestination = "create",
                        modifier = Modifier.widthIn(max = 900.dp).fillMaxSize(),
                    ) {
                        composable("create") { CreateScreen(vm, e, c, p, { go("voices") }, render) }
                        composable("voices") {
                            VoicesScreen(vm, e, c, { go("create") }) { voice ->
                                val catalog = c
                                val language = e.language
                                if (vm.audition.value.first == voice.id) vm.stopAudition()
                                else withProviderConsent { vm.playAudition(voice, catalog, language) }
                            }
                        }
                        composable("projects") { ProjectsScreen(vm) { go("create") } }
                        composable("settings") { SettingsScreen(vm, settings, c, list) }
                    }
                }
            }
            if (setup)
                Sheet(
                    tr(R.string.setup),
                    {
                        setup = false
                        vm.setting("setupSeen", "true")
                    },
                ) {
                    Setup(c, vm)
                }
            if (consent != null)
                AlertDialog(
                    onDismissRequest = { consent = null },
                    title = { Text(tr(R.string.consent_title)) },
                    text = { Text(tr(R.string.consent_desc) + "\n" + consent?.first.orEmpty()) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val run = consent?.second
                                consent = null
                                run?.invoke()
                            }
                        ) {
                            Text(tr(R.string.send))
                        }
                    },
                    dismissButton = { Small(tr(R.string.cancel)) { consent = null } },
                )
        }
    }
}

@Composable
fun Setup(c: Catalog, vm: StudioViewModel) {
    if (onlineVoice(c.provider)) {
        Detail(tr(when (c.provider) {
            ELEVEN -> R.string.eleven_setup
            GEMINI -> R.string.gemini_setup
            else -> R.string.backend_setup
        }))
        Small(tr(R.string.refresh)) { vm.refresh() }
        return
    }
    val ctx = LocalContext.current
    Detail(tr(R.string.setup_info))
    Detail(
        tr(R.string.install_status) +
            " · " +
            c.installed.joinToString(", ").ifEmpty { tr(R.string.none) }
    )
    OutlinedButton(
        onClick = {
            val opened =
                listOf(
                        Intent("com.android.settings.TTS_SETTINGS"),
                        Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
                        Intent(android.provider.Settings.ACTION_SETTINGS),
                    )
                    .any {
                        runCatching {
                                ctx.startActivity(it)
                                true
                            }
                            .getOrDefault(false)
                    }
            if (!opened) vm.notice.value = "missing_engine"
        }
    ) {
        Text(tr(R.string.open_settings))
    }
    Small(tr(R.string.refresh)) { vm.refresh() }
}

@Composable
fun ModeChips(e: Editor, vm: StudioViewModel) {
    Chips(
        listOf(
            "Offline" to tr(R.string.local),
            "Online" to tr(R.string.cloud),
            "Auto" to tr(R.string.auto),
        ),
        e.mode.name,
    ) { v ->
        vm.setEditor { it.copy(mode = Mode.valueOf(v)) }
    }
}

@Composable
fun LanguageChips(value: String, change: (String) -> Unit) {
    Chips(
        listOf(
            "mixed" to tr(R.string.mixed),
            "ta" to tr(R.string.tamil),
            "en" to tr(R.string.english),
        ),
        value,
        change,
    )
}

@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

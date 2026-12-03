package studio.tamil.voice.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import studio.tamil.voice.*
import studio.tamil.voice.R
import studio.tamil.voice.data.*
import studio.tamil.voice.domain.*
import studio.tamil.voice.speech.*

fun Modifier.semanticsLabel(s: String) = semantics { contentDescription = s }

@Composable
fun VoicesScreen(
    vm: StudioViewModel,
    e: Editor,
    c: Catalog,
    back: () -> Unit,
    play: (Voice) -> Unit,
) {
    val audition by vm.audition.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, c.provider, c.endpoint) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) vm.stopAudition(clear = true)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.stopAudition(clear = true)
        }
    }
    val prefs by vm.settings.collectAsStateWithLifecycle()
    val history by vm.projects.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var lang by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf("name") }
    var fav by rememberSaveable { mutableStateOf(false) }
    var filters by rememberSaveable { mutableStateOf(false) }
    val stars = remember(prefs) { vm.stars(prefs) }
    val items =
        remember(c.voices, query, lang, sort, stars, fav, history) {
            visibleVoices(
                c.voices,
                query,
                lang,
                stars.takeIf { fav },
                sort,
                history.map { it.voiceId },
            )
        }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Header(tr(R.string.voices))
            ModeChips(e, vm)
        }
        item {
            OutlinedTextField(
                query,
                { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(tr(R.string.search)) },
            )
            Row {
                Small(tr(R.string.sort) + " / " + tr(R.string.language)) { filters = !filters }
                Small(tr(R.string.favorites) + (if (fav) " ✓" else "")) { fav = !fav }
            }
        }
        if (filters)
            item {
                Chips(
                    listOf(
                        "all" to tr(R.string.all),
                        "ta" to tr(R.string.tamil),
                        "en" to tr(R.string.english),
                    ),
                    lang,
                ) {
                    lang = it
                }
                Chips(
                    listOf(
                        "name" to tr(R.string.name),
                        "quality" to tr(R.string.quality),
                        "language" to tr(R.string.language),
                        "style" to tr(R.string.style),
                        "recent" to tr(R.string.recent),
                    ),
                    sort,
                ) {
                    sort = it
                }
            }
        if (c.busy)
            item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Detail(tr(R.string.loading))
            }
        if (!c.busy && items.isEmpty())
            item {
                Panel {
                    Sub(tr(R.string.no_voices))
                    if (c.error.isNotBlank()) Detail(tr(label(c.error)))
                    Setup(c, vm)
                }
            }
        items(items, key = { it.id }) { v ->
            Panel {
                Sub(v.name)
                Detail(
                    v.provider +
                        " · " +
                        tr(if (v.offline) R.string.no_internet else R.string.internet)
                )
                Detail(
                    tr(
                        if (v.languages.any { it.substringBefore('-') == "ta" }) R.string.tamil_yes
                        else R.string.tamil_no
                    ) + " · " + v.languages.joinToString()
                )
                listOf(v.accent, v.description, v.ageStyle, v.tamilQuality, v.limitation)
                    .filter { it.isNotBlank() }
                    .forEach { Detail(it) }
                Row {
                    Small(tr(R.string.select)) {
                        vm.setEditor {
                            it.copy(
                                voiceId = v.id,
                                language =
                                    if (vm.compatible(it, v, c)) it.language
                                    else v.languages.first().substringBefore('-'),
                            )
                        }
                        back()
                    }
                    val sampleLabel = when {
                        audition.first != v.id -> R.string.play_sample
                        audition.second -> R.string.cancel
                        else -> R.string.stop_sample
                    }
                    Small(tr(sampleLabel)) { play(v) }
                    Small(
                        if (v.id in stars) "★ " + tr(R.string.favorite)
                        else "☆ " + tr(R.string.favorite)
                    ) {
                        vm.voiceStar(v.id)
                    }
                }
                if (audition.first == v.id && audition.second) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Detail(tr(R.string.preparing_sample))
                }
            }
        }
    }
}

@Composable
fun ProjectsScreen(vm: StudioViewModel, open: () -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    var lang by rememberSaveable { mutableStateOf("all") }
    var mode by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf("new") }
    var filter by rememberSaveable { mutableStateOf(false) }
    var bulk by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var deleting by remember { mutableStateOf(emptyList<String>()) }
    var renaming by remember { mutableStateOf<ProjectSummary?>(null) }
    val all by
        remember(q) { vm.dao.projects(q) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val list =
        remember(all, lang, mode, sort) {
            all.filter {
                    (lang == "all" || it.language == lang) &&
                        (mode == "all" || (mode == "offline") == (it.provider == "offline"))
                }
                .let {
                    when (sort) {
                        "name" -> it.sortedBy { v -> v.title }
                        "old" -> it.sortedBy { v -> v.modified }
                        else -> it
                    }
                }
        }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Header(tr(R.string.projects)) }
        item {
            OutlinedTextField(
                q,
                { q = it },
                singleLine = true,
                label = { Text(tr(R.string.search)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row {
                Small(tr(R.string.sort)) { filter = !filter }
                Small(tr(R.string.bulk)) {
                    bulk = !bulk
                    selected = emptySet()
                }
                if (bulk)
                    Small(tr(R.string.delete), selected.isNotEmpty()) {
                        deleting = selected.toList()
                    }
            }
        }
        if (filter)
            item {
                Chips(
                    listOf(
                        "all" to tr(R.string.all),
                        "ta" to tr(R.string.tamil),
                        "en" to tr(R.string.english),
                        "mixed" to tr(R.string.mixed),
                    ),
                    lang,
                ) {
                    lang = it
                }
                Chips(
                    listOf(
                        "all" to tr(R.string.all),
                        "offline" to tr(R.string.local),
                        "online" to tr(R.string.cloud),
                    ),
                    mode,
                ) {
                    mode = it
                }
                Chips(
                    listOf(
                        "new" to tr(R.string.newest),
                        "old" to tr(R.string.oldest),
                        "name" to tr(R.string.name),
                    ),
                    sort,
                ) {
                    sort = it
                }
            }
        if (list.isEmpty()) item { Detail(tr(R.string.no_projects)) }
        items(list, key = { it.id }) { p ->
            var more by remember { mutableStateOf(false) }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (bulk)
                        Checkbox(
                            p.id in selected,
                            { yes -> selected = if (yes) selected + p.id else selected - p.id },
                        )
                    Column(Modifier.weight(1f)) {
                        Sub(p.title)
                        Detail(
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date(p.modified)) + " · " + tr(label(p.status))
                        )
                    }
                    Box {
                        Small(tr(R.string.more)) { more = true }
                        DropdownMenu(more, { more = false }) {
                            listOf(
                                    R.string.rename to { renaming = p },
                                    R.string.duplicate to { vm.duplicate(p.id) },
                                    R.string.favorite to { vm.star(p.id) },
                                    R.string.delete to { deleting = listOf(p.id) },
                                )
                                .forEach { (s, act) ->
                                    DropdownMenuItem(
                                        text = { Text(tr(s)) },
                                        onClick = {
                                            more = false
                                            act()
                                        },
                                    )
                                }
                        }
                    }
                }
                Detail(
                    (if (p.favorite) "★ · " else "") +
                        tr(label(p.language)) +
                        " · " +
                        tr(label(p.provider)) +
                        (if (p.duration > 0) " · " + clock(p.duration) else "")
                )
                if (p.status == Status.Failed) Detail(tr(label(p.issue)))
                Row {
                    Small(tr(R.string.edit)) {
                        vm.load(p.id)
                        open()
                    }
                    if (p.status == Status.Queued) Small(tr(R.string.cancel)) { vm.cancel(p.id) }
                }
                if (p.status == Status.Ready) FileActions(p.title, p.path, p.format, vm)
            }
        }
    }
    if (deleting.isNotEmpty())
        ConfirmDelete({ deleting = emptyList() }) {
            vm.delete(deleting)
            deleting = emptyList()
            selected = emptySet()
        }
    renaming?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(tr(R.string.rename)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(tr(R.string.name)) }) },
            confirmButton = {
                Small(tr(R.string.apply), name.isNotBlank()) {
                    vm.rename(p.id, name)
                    renaming = null
                }
            },
            dismissButton = { Small(tr(R.string.cancel)) { renaming = null } },
        )
    }
}

@Composable
fun ConfirmDelete(close: () -> Unit, action: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr(R.string.delete_title)) },
        text = { Text(tr(R.string.delete_confirm)) },
        confirmButton = { Small(tr(R.string.delete), click = action) },
        dismissButton = { Small(tr(R.string.cancel), click = close) },
    )
}

@Composable
fun SettingsScreen(
    vm: StudioViewModel,
    s: Map<String, String>,
    c: Catalog,
    projects: List<ProjectSummary>,
) {
    var sheet by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val cloud = s["cloudProvider"] ?: "proxy"
    val credentials by vm.credentials.collectAsStateWithLifecycle()
    val cloning by vm.cloning.collectAsStateWithLifecycle()
    var apiKey by remember(cloud) { mutableStateOf("") }
    var voiceId by remember(s["elevenVoiceId"]) { mutableStateOf(s["elevenVoiceId"].orEmpty()) }
    var accessToken by remember(s["endpoint"]) { mutableStateOf("") }
    val endpoint = s["endpoint"] ?: BuildConfig.PROXY_URL
    val rules by vm.rules.collectAsStateWithLifecycle()
    val e by vm.editor.collectAsStateWithLifecycle()
    var url by remember(s["endpoint"]) { mutableStateOf(s["endpoint"] ?: BuildConfig.PROXY_URL) }
    Page {
        Header(tr(R.string.settings))
        Panel {
            Sub(tr(R.string.appearance))
            Text(tr(R.string.app_language))
            Chips(
                listOf("system" to tr(R.string.system), "en" to "English", "ta" to "தமிழ்"),
                s["appLang"] ?: "system",
            ) {
                vm.setting("appLang", it)
            }
            Text(tr(R.string.theme))
            Chips(
                listOf(
                    "system" to tr(R.string.system),
                    "light" to tr(R.string.light),
                    "dark" to tr(R.string.dark),
                ),
                s["theme"] ?: "system",
            ) {
                vm.setting("theme", it)
            }
            Toggle(tr(R.string.highlight), s["highlight"] != "false") {
                vm.setting("highlight", it.toString())
            }
        }
        Panel {
            Sub(tr(R.string.defaults))
            ModeChips(e, vm)
            LanguageChips(e.language) { v -> vm.setEditor { it.copy(language = v) } }
            Detail(vm.chosen(e, c)?.name ?: tr(R.string.missing_voice))
            Small(tr(R.string.options)) { sheet = "exp" }
            Small(tr(R.string.use_defaults)) {
                vm.chosen(e, c)?.let { v -> vm.setEditor { it.copy(voiceId = v.id) } }
                vm.defaults()
            }
            Toggle(tr(R.string.autosave), s["autosave"] != "false") {
                vm.setting("autosave", it.toString())
            }
            Toggle(tr(R.string.auto_prepare), e.prep.enabled) { a ->
                vm.setEditor { it.copy(prep = it.prep.copy(enabled = a)) }
                vm.setting("normalize", a.toString())
            }
            Small(tr(R.string.dictionary)) { sheet = "dict" }
        }
        Panel {
            Sub(tr(R.string.provider))
            Chips(
                listOf(GEMINI, ELEVEN, "proxy").map { it to tr(label(it)) },
                cloud,
            ) { vm.setting("cloudProvider", it) }
            if (directVoice(cloud)) {
                Detail(tr(if (cloud == GEMINI) R.string.gemini_setup else R.string.eleven_setup))
                if (c.provider == cloud && !c.busy && c.error.isNotBlank()) Detail(tr(label(c.error)))
                val configured = credentials[cloud].orEmpty().isNotEmpty()
                OutlinedTextField(
                    apiKey,
                    { apiKey = it },
                    label = {
                        Text(tr(when {
                            configured -> R.string.replace_key
                            cloud == GEMINI -> R.string.gemini_api_key
                            else -> R.string.eleven_api_key
                        }))
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (cloud == ELEVEN) OutlinedTextField(
                    voiceId, { voiceId = it.take(128) }, label = { Text(tr(R.string.eleven_voice_id)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Small(tr(R.string.apply), (apiKey.isNotBlank() || configured) && !cloning) {
                        vm.saveVoiceKey(cloud, apiKey.takeIf { it.isNotBlank() }, if (cloud == ELEVEN) voiceId else "")
                        apiKey = ""
                    }
                    if (configured) Small(tr(R.string.remove_key), !cloning) {
                        vm.saveVoiceKey(cloud, "")
                    }
                }
                if (cloud == ELEVEN) {
                    Small(tr(R.string.clone_voice), configured && !cloning) { sheet = "clone" }
                    if (cloning) Detail(tr(R.string.clone_working))
                }
            } else {
                Detail(tr(R.string.backend_setup))
                OutlinedTextField(
                    url,
                    { url = it.trim() },
                    label = { Text(tr(R.string.endpoint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(accessToken, { accessToken = it },
                    label = { Text(tr(R.string.backend_token)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Small(tr(R.string.apply)) {
                        vm.saveProxy(url, accessToken)
                        accessToken = ""
                    }
                    if (vm.proxyRoute(endpoint).contains('|')) {
                        Small(tr(R.string.remove_key)) { vm.clearProxyToken(endpoint) }
                    }
                }
                Small(tr(R.string.replicated_voices), endpoint.isNotBlank()) { sheet = "replicas" }
            }
        }
        Panel {
            Sub(tr(R.string.storage))
            Detail("${projects.size} " + tr(R.string.projects))
            Small(tr(R.string.clear_cache)) { vm.clearCache() }
            Small(tr(R.string.delete_all), projects.isNotEmpty()) { confirm = true }
        }
        Panel {
            Small(tr(R.string.privacy)) { sheet = "privacy" }
            Small(tr(R.string.help)) { sheet = "help" }
            Small(tr(R.string.about)) { sheet = "about" }
        }
    }
    if (confirm)
        ConfirmDelete({ confirm = false }) {
            vm.delete(projects.map { it.id })
            vm.clearCache()
            vm.text("")
            vm.setting("draft", "")
            confirm = false
        }
    if (sheet.isNotBlank())
        Sheet(
            tr(
                when (sheet) {
                    "dict" -> R.string.dictionary
                    "clone" -> R.string.clone_voice
                    "replicas" -> R.string.replicated_voices
                    "exp" -> R.string.options
                    "help" -> R.string.help
                    "privacy" -> R.string.privacy
                    else -> R.string.about
                }
            ),
            { sheet = "" },
        ) {
            when (sheet) {
                "dict" -> Dictionary(vm, rules)
                "clone" -> CloneVoice { name, sample, clean ->
                    vm.cloneVoice(name, sample, clean)
                    sheet = ""
                }
                "replicas" -> ReplicatedVoices(vm, endpoint)
                "exp" -> Expression(e, vm.chosen(e, c), vm)
                "help" -> Setup(c, vm)
                "privacy" -> Detail(tr(R.string.privacy_info))
                else -> Detail(tr(R.string.about_info))
            }
        }
}

@Composable
private fun CloneVoice(submit: (String, android.net.Uri, Boolean) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var sample by remember { mutableStateOf<android.net.Uri?>(null) }
    var permission by remember { mutableStateOf(false) }
    var clean by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) {
            sample = it
            permission = false
        }
    }
    Detail(tr(R.string.clone_instructions))
    OutlinedTextField(name, { name = it.take(80) },
        label = { Text(tr(R.string.clone_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Small(tr(if (sample == null) R.string.clone_pick else R.string.clone_picked)) {
        picker.launch(arrayOf("audio/*"))
    }
    Toggle(tr(R.string.clone_clean), clean) { clean = it }
    Toggle(tr(R.string.clone_permission), permission) { permission = it }
    Small(tr(R.string.clone_upload), permission && sample != null && name.isNotBlank()) {
        sample?.let { submit(name, it, clean) }
    }
}

@Composable
private fun ReplicatedVoices(vm: StudioViewModel, endpoint: String) {
    val available by vm.replicaAvailable.collectAsStateWithLifecycle()
    val voices by vm.replicas.collectAsStateWithLifecycle()
    val busy by vm.replicaBusy.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    var reference by remember { mutableStateOf<android.net.Uri?>(null) }
    var consent by remember { mutableStateOf<android.net.Uri?>(null) }
    var approved by remember { mutableStateOf(false) }
    var deletion by remember { mutableStateOf<ReplicaVoice?>(null) }
    val chooseReference = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { reference = it; approved = false }
    }
    val chooseConsent = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { consent = it; approved = false }
    }
    LaunchedEffect(endpoint) { vm.loadReplicas(endpoint) }
    LaunchedEffect(voices) {
        if (voices.any { it.status == "processing" }) {
            kotlinx.coroutines.delay(2500)
            vm.loadReplicas(endpoint)
            vm.refresh()
        }
    }
    Small(tr(R.string.refresh), !busy) { vm.loadReplicas(endpoint); vm.refresh() }
    for (voice in voices) {
        Sub(voice.name)
        Detail(tr(label(voice.status)) + if (voice.error.isNotEmpty()) " · " + tr(R.string.provider_failed) else "")
        Small(tr(R.string.delete), !busy && voice.status !in setOf("processing", "deleting")) { deletion = voice }
    }
    if (!available) Detail(tr(R.string.replica_disabled))
    else {
        Detail(tr(R.string.replica_instructions))
        OutlinedTextField(name, { name = it.take(80) }, label = { Text(tr(R.string.clone_name)) },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Small(tr(if (reference == null) R.string.replica_reference else R.string.replica_reference_ready), !busy) {
            chooseReference.launch(arrayOf("audio/*"))
        }
        Small(tr(if (consent == null) R.string.replica_consent else R.string.replica_consent_ready), !busy) {
            chooseConsent.launch(arrayOf("audio/*"))
        }
        Toggle(tr(R.string.replica_confirm), approved) { approved = it }
        Small(tr(R.string.replica_upload), !busy && approved && name.isNotBlank() &&
            reference != null && consent != null && reference != consent) {
            val sample = reference
            val permission = consent
            if (sample != null && permission != null) {
                vm.replicate(endpoint, name.trim(), sample, permission)
                approved = false
            }
        }
    }
    deletion?.let { voice ->
        AlertDialog(onDismissRequest = { deletion = null },
            title = { Text(tr(R.string.delete) + " · " + voice.name) },
            text = { Text(tr(R.string.replica_delete_confirmation)) },
            confirmButton = { Small(tr(R.string.delete)) { vm.deleteReplica(endpoint, voice.id); deletion = null } },
            dismissButton = { Small(tr(R.string.cancel)) { deletion = null } })
    }
}

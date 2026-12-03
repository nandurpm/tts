package studio.tamil.voice

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.media.MediaMetadataRetriever
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import studio.tamil.voice.data.*
import studio.tamil.voice.domain.*
import studio.tamil.voice.speech.*

data class Editor(
    val text: String = "",
    val language: String = "mixed",
    val mode: Mode = Mode.Offline,
    val voiceId: String = "",
    val expression: ExpressionSettings = ExpressionSettings(),
    val prep: Preparation = Preparation(),
    val format: String = "wav",
)

data class Catalog(
    val voices: List<Voice> = emptyList(),
    val provider: String = "offline",
    val busy: Boolean = true,
    val error: String = "",
    val endpoint: String = "",
    val installed: Set<String> = emptySet(),
    val engine: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class StudioViewModel
@Inject
constructor(
    @ApplicationContext private val ctx: Context,
    val dao: StudioDao,
    private val prefs: StudioPrefs,
    network: Network,
    private val cloud: CloudProviders,
    private val keys: VoiceKeys,
) : ViewModel() {
    private val _editor = MutableStateFlow(Editor())
    val editor = _editor.asStateFlow()
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val rules = dao.rules().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = prefs.data.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val connected =
        network.state.stateIn(viewModelScope, SharingStarted.Eagerly, network.connected())
    private val refresh = MutableStateFlow(0)
    private val initialized = MutableStateFlow(false)
    val active = MutableStateFlow("")
    val current =
        active.flatMapLatest(dao::observe).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val past = ArrayDeque<String>()
    private val future = ArrayDeque<String>()
    var undoAvailable = MutableStateFlow(false)
        private set

    var redoAvailable = MutableStateFlow(false)
        private set

    val notice = MutableStateFlow("")
    val credentials = MutableStateFlow(credentialRevisions())
    val cloning = MutableStateFlow(false)

    private fun credentialRevisions() = listOf(GEMINI, ELEVEN).associateWith(keys::revision)
    private val proxyRefresh = MutableStateFlow(0)
    val audition = MutableStateFlow(Pair("", false))
    private var auditionJob: Job? = null
    private var auditionPlayer: ExoPlayer? = null
    private val auditionFiles = linkedMapOf<String, File>()
    val replicas = MutableStateFlow<List<ReplicaVoice>>(emptyList())
    val replicaAvailable = MutableStateFlow(false)
    val replicaBusy = MutableStateFlow(false)
    private var replicaLoad: Job? = null

    fun proxyRoute(endpoint: String): String {
        if (endpoint.isBlank()) return ""
        return runCatching {
            val address = ProxyProvider.endpoint(endpoint)
            val revision = cloud.revision(address)
            if (revision.isEmpty()) address else "$address|$revision"
        }.getOrDefault(endpoint)
    }

    private val _catalog = MutableStateFlow(Catalog())
    val catalog = _catalog.asStateFlow()
    val prepared =
        combine(editor, rules) { e, r -> e to r }
            .mapLatest { (e, r) -> withContext(Dispatchers.Default) { normalize(e, r) } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    private fun normalize(e: Editor, r: List<Rule>) =
        TamilText.normalize(
            e.text,
            e.language,
            e.prep,
            r.map { PronunciationRule(it.original, it.spoken, it.preserve) },
        )

    init {
        viewModelScope.launch {
            val s = prefs.data.first()
            _editor.value =
                Editor(
                    text = if (s["autosave"] != "false") s["draft"].orEmpty() else "",
                    language = s["language"] ?: "mixed",
                    mode =
                        runCatching { Mode.valueOf(s["mode"].orEmpty()) }
                            .getOrDefault(Mode.Offline),
                    voiceId = s["voice"].orEmpty(),
                    expression = ExpressionSettings.read(s["expression"] ?: "{}"),
                    prep =
                        Preparation(
                            numbers = s["numbers"] == "true",
                            punctuation = s["punctuation"] != "false",
                            enabled = s["normalize"] != "false",
                            technical = s["technical"] == "true",
                            abbreviations = s["abbreviations"] == "true",
                        ),
                )
            active.value = s["active"].orEmpty()
            initialized.value = true
            // Repair a process death between the Room insert and WorkManager enqueue.
            for (p in dao.pending()) RenderWorker.schedule(ctx, p)
        }
        viewModelScope.launch {
            initialized.filter { it }.first()
            combine(
                    editor.map { it.mode }.distinctUntilChanged(),
                    connected,
                    settings.map {
                        Triple(it["cloudProvider"] ?: "proxy", it["endpoint"] ?: BuildConfig.PROXY_URL,
                            it["elevenVoiceId"].orEmpty())
                    }.distinctUntilChanged(),
                    credentials,
                    combine(refresh, proxyRefresh) { _, _ -> Unit },
                ) { mode, on, config, revisions, _ ->
                    val (selected, url, manualVoice) = config
                    val provider = when {
                        effectiveMode(mode, on) == Mode.Offline -> "offline"
                        directVoice(selected) -> selected
                        url.isBlank() -> "demo"
                        else -> "proxy"
                    }
                    val endpoint = when (provider) {
                        GEMINI -> revisions[provider].orEmpty()
                        ELEVEN -> revisions[provider].orEmpty().let { revision ->
                            if (revision.isNotEmpty() && manualVoice.isNotEmpty()) "$revision|$manualVoice" else revision
                        }
                        "proxy" -> proxyRoute(url)
                        else -> url
                    }
                    Triple(provider, on, endpoint)
                }
                .collectLatest { (provider, on, url) ->
                    _catalog.value = Catalog(busy = true)
                    val device =
                        withContext(Dispatchers.IO) {
                            try {
                                DeviceProvider.open(ctx).use { true to it.listVoices() }
                            } catch (e: Exception) {
                                currentCoroutineContext().ensureActive()
                                false to emptyList<Voice>()
                            }
                        }
                    val installed =
                        device.second
                            .flatMap { it.languages }
                            .map { it.substringBefore('-') }
                            .toSet()
                    try {
                        val voices =
                            when (provider) {
                                "offline" -> device.second
                                "demo" ->
                                    device.second.map { it.copy(provider = "Demo · device TTS") }
                                else ->
                                    if (on && url.isNotBlank())
                                        withContext(Dispatchers.IO) { cloud.provider(provider, url).listVoices() }
                                    else emptyList()
                            }
                        _catalog.value =
                            Catalog(
                                voices,
                                provider,
                                false,
                                when {
                                    onlineVoice(provider) && !on -> "network"
                                    directVoice(provider) && url.isBlank() -> "provider_key"
                                    !onlineVoice(provider) && !device.first -> "missing_engine"
                                    voices.isEmpty() -> "missing_voice"
                                    else -> ""
                                },
                                url,
                                installed,
                                device.first,
                            )
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        _catalog.value =
                            Catalog(
                                emptyList(),
                                provider,
                                false,
                                issue(e),
                                url,
                                installed,
                                device.first,
                            )
                    }
                }
        }
        viewModelScope.launch {
            initialized.filter { it }.first()
            combine(
                    editor.map { it.text }.distinctUntilChanged(),
                    settings.map { it["autosave"] != "false" }.distinctUntilChanged(),
                ) { s, enabled ->
                    s to enabled
                }
                .debounce(350)
                .collect { (s, enabled) -> if (enabled) prefs.set("draft", s) }
        }
    }

    fun setEditor(f: (Editor) -> Editor) {
        _editor.update(f)
    }

    fun text(s: String) {
        if (s.length > TamilText.MAX_SCRIPT) {
            notice.value = "text_limit"
            return
        }
        val old = editor.value.text
        if (s == old) return
        if (past.size >= 24) past.removeFirst()
        past.addLast(old)
        future.clear()
        setEditor { it.copy(text = s) }
        historyFlags()
    }

    private fun historyFlags() {
        undoAvailable.value = past.isNotEmpty()
        redoAvailable.value = future.isNotEmpty()
    }

    fun undo() {
        if (past.isNotEmpty()) {
            future.addLast(editor.value.text)
            setEditor { it.copy(text = past.removeLast()) }
            historyFlags()
        }
    }

    fun redo() {
        if (future.isNotEmpty()) {
            past.addLast(editor.value.text)
            setEditor { it.copy(text = future.removeLast()) }
            historyFlags()
        }
    }

    fun refresh() {
        refresh.value++
    }

    fun setting(k: String, v: String) {
        viewModelScope.launch {
            prefs.set(k, v)
            if (k == "autosave" && v == "false") prefs.set("draft", "")
        }
    }



    fun saveProxy(endpoint: String, token: String) {
        viewModelScope.launch {
            try {
                val canonical = if (endpoint.isBlank()) "" else ProxyProvider.endpoint(endpoint)
                if (token.isNotBlank()) {
                    require(canonical.isNotEmpty())
                    withContext(Dispatchers.IO) { cloud.saveToken(canonical, token.trim()) }
                }
                prefs.set("endpoint", canonical)
                proxyRefresh.value++
                notice.value = "saved"
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                notice.value = "invalid_url"
            }
        }
    }

    fun clearProxyToken(endpoint: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { cloud.saveToken(endpoint, "") }
            proxyRefresh.value++
            notice.value = "saved"
        }
    }

    fun playAudition(voice: Voice, submitted: Catalog, language: String) {
        val current = catalog.value
        if (current.busy || current.provider != submitted.provider || current.endpoint != submitted.endpoint ||
            current.voices.none { it.id == voice.id }) {
            notice.value = "missing_voice"
            return
        }
        if (audition.value.first == voice.id) {
            stopAudition()
            return
        }
        stopAudition()
        val available = voice.languages.map { it.substringBefore('-') }
        val selected = when {
            language == "mixed" && onlineVoice(current.provider) && available.containsAll(listOf("ta", "en")) -> "mixed"
            language in available -> language
            "ta" in available -> "ta"
            else -> "en"
        }
        val sample = when (selected) {
            "mixed" -> "இந்த ரிலே எப்படி வேலை செய்யுது? It helps us control a motor safely."
            "ta" -> "ஒரு மோட்டாரைச் சுழற்றினால் மின்சாரம் உருவாகுமா? வாங்க, எப்படின்னு பார்க்கலாம்."
            else -> "What happens when we spin a motor? Let's find out how it can generate electricity."
        }
        val key = hash(JSONArray(listOf(current.provider, current.endpoint, voice.id, selected)).toString())
        audition.value = voice.id to true
        auditionJob = viewModelScope.launch {
            try {
                val cached = auditionFiles[key]?.takeIf { it.isFile }
                val file = cached ?: File.createTempFile("audition-", ".wav", ctx.cacheDir).also { output ->
                    try {
                        withContext(Dispatchers.IO) {
                            val request = SpeechRequest(sample, selected, voice, ExpressionSettings(),
                                "wav", UUID.randomUUID().toString())
                            if (onlineVoice(current.provider)) cloud.provider(current.provider, current.endpoint)
                                .generateSpeech(request, output)
                            else DeviceProvider.open(ctx).use { it.generateSpeech(request, output) }
                        }
                        if (auditionFiles.size >= 6) auditionFiles.remove(auditionFiles.keys.first())?.delete()
                        auditionFiles[key] = output
                    } finally {
                        if (auditionFiles[key] != output) output.delete()
                    }
                }
                ensureActive()
                val player = ExoPlayer.Builder(ctx).build()
                auditionPlayer = player
                player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                player.setHandleAudioBecomingNoisy(true)
                player.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying && auditionPlayer === player) audition.value = voice.id to false
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED && auditionPlayer === player) stopAudition()
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        if (auditionPlayer === player) {
                            stopAudition()
                            notice.value = "unsupported_audio"
                        }
                    }
                })
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                player.prepare()
                player.play()
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                stopAudition()
                notice.value = issue(error)
            }
        }
    }

    fun stopAudition(clear: Boolean = false) {
        auditionJob?.cancel()
        auditionJob = null
        val player = auditionPlayer
        auditionPlayer = null
        player?.release()
        audition.value = "" to false
        if (clear) {
            auditionFiles.values.forEach(File::delete)
            auditionFiles.clear()
        }
    }

    fun loadReplicas(endpoint: String) {
        replicaLoad?.cancel()
        replicaAvailable.value = false
        replicas.value = emptyList()
        if (endpoint.isBlank()) return
        replicaLoad = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val provider = cloud.at(proxyRoute(endpoint))
                    provider.replicationAvailable() to provider.replicas()
                }
                replicaAvailable.value = result.first
                replicas.value = result.second
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (error !is retrofit2.HttpException || error.code() != 404) notice.value = issue(error)
            }
        }
    }

    fun replicate(endpoint: String, name: String, reference: Uri, consent: Uri) {
        if (replicaBusy.value || !replicaAvailable.value || reference == consent) return
        val route = proxyRoute(endpoint)
        replicaBusy.value = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val sample = readWavSample(reference)
                    val approval = readWavSample(consent)
                    cloud.at(route).replicate(name, sample, approval)
                }
                notice.value = "replica_queued"
                loadReplicas(endpoint)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                notice.value = issue(error)
            } finally {
                replicaBusy.value = false
            }
        }
    }

    fun deleteReplica(endpoint: String, id: String) {
        if (replicaBusy.value) return
        val route = proxyRoute(endpoint)
        replicaBusy.value = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { cloud.at(route).removeReplica(id) }
                loadReplicas(endpoint)
                refresh()
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                notice.value = issue(error)
            } finally {
                replicaBusy.value = false
            }
        }
    }

    private fun readWavSample(uri: Uri): ByteArray {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { stream ->
            val result = java.io.ByteArrayOutputStream()
            val block = ByteArray(8192)
            while (true) {
                val read = stream.read(block)
                if (read < 0) break
                require(result.size() + read <= MAX_SAMPLE_BYTES) { "clone_size" }
                result.write(block, 0, read)
            }
            result.toByteArray()
        } ?: error("clone_sample")
        require(bytes.size >= 44 && bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
            bytes.copyOfRange(8, 12).contentEquals("WAVE".toByteArray())) { "clone_sample" }
        return bytes
    }

    override fun onCleared() {
        stopAudition(clear = true)
        super.onCleared()
    }

    fun saveVoiceKey(provider: String, value: String?, voiceId: String = "") {
        if (!directVoice(provider)) return
        viewModelScope.launch {
            try {
                val manualVoice = voiceId.trim()
                if (provider == ELEVEN && manualVoice.isNotEmpty() && !providerVoiceId.matches(manualVoice)) {
                    notice.value = "provider_voice_unavailable"
                    return@launch
                }
                if (value != null) withContext(Dispatchers.IO) { keys.save(provider, value.trim()) }
                credentials.value = credentialRevisions()
                if (credentials.value[provider].orEmpty().isNotEmpty()) {
                    val settings = mutableMapOf("cloudProvider" to provider, "mode" to Mode.Online.name)
                    if (provider == ELEVEN) settings["elevenVoiceId"] = manualVoice
                    prefs.setAll(settings)
                    setEditor { it.copy(mode = Mode.Online) }
                    refresh()
                }
                notice.value = "saved"
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                notice.value = "provider_key"
            }
        }
    }

    fun cloneVoice(name: String, sample: Uri, clean: Boolean) {
        if (cloning.value) return
        val revision = credentials.value[ELEVEN].orEmpty()
        cloning.value = true
        viewModelScope.launch {
            try {
                val id = withContext(Dispatchers.IO) {
                    val provider = cloud.eleven(revision)
                    val resolver = ctx.contentResolver
                    val filename = resolver.query(sample, arrayOf(OpenableColumns.DISPLAY_NAME),
                        null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else "" }.orEmpty()
                    val extension = filename.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
                    require(extension in setOf("wav", "mp3", "m4a")) { "clone_sample" }
                    val data = resolver.openInputStream(sample)?.use { stream ->
                        val buffer = java.io.ByteArrayOutputStream()
                        val block = ByteArray(8192)
                        while (true) {
                            val read = stream.read(block)
                            if (read < 0) break
                            require(buffer.size() + read <= MAX_SAMPLE_BYTES) { "clone_size" }
                            buffer.write(block, 0, read)
                        }
                        buffer.toByteArray()
                    } ?: error("clone_sample")
                    val metadata = MediaMetadataRetriever()
                    try {
                        metadata.setDataSource(ctx, sample)
                        val ms = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0
                        require(ms in 10_000..180_000 &&
                            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" &&
                            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes"
                        ) { "clone_sample" }
                    } catch (_: RuntimeException) {
                        error("clone_sample")
                    } finally {
                        metadata.release()
                    }
                    provider.clone(name.trim(), data, extension, clean)
                }
                prefs.set("cloudProvider", ELEVEN)
                setEditor { it.copy(mode = Mode.Online, voiceId = id) }
                refresh()
                notice.value = "clone_done"
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                notice.value = issue(error)
            } finally {
                cloning.value = false
            }
        }
    }

    fun defaults() {
        val e = editor.value
        viewModelScope.launch {
            prefs.setAll(
                mapOf(
                    "language" to e.language,
                    "mode" to e.mode.name,
                    "voice" to e.voiceId,
                    "expression" to e.expression.json().toString(),
                    "numbers" to e.prep.numbers.toString(),
                    "normalize" to e.prep.enabled.toString(),
                    "punctuation" to e.prep.punctuation.toString(),
                    "abbreviations" to e.prep.abbreviations.toString(),
                    "technical" to e.prep.technical.toString(),
                )
            )
            notice.value = "saved"
        }
    }

    fun compatible(
        e: Editor,
        v: Voice,
        c: Catalog,
        script: String = TamilText.language(e.text),
    ): Boolean {
        val langs = v.languages.map { it.substringBefore('-') }
        if (e.language != "mixed") return e.language in langs
        return when {
            script == "mixed" && onlineVoice(c.provider) -> "ta" in langs && "en" in langs
            script == "mixed" -> "ta" in c.installed && "en" in c.installed
            script in setOf("ta", "en") -> script in langs
            else -> true
        }
    }

    fun chosen(e: Editor, c: Catalog): Voice? {
        val script = TamilText.language(e.text)
        val choices = c.voices.filter { compatible(e, it, c, script) }
        return choices.firstOrNull { it.id == e.voiceId }
            ?: choices.firstOrNull { it.languages.any { l -> l.startsWith("ta") } }
            ?: choices.firstOrNull()
    }

    fun save(
        generate: Boolean,
        section: String? = null,
        authorizedEndpoint: String? = null,
        authorizedProvider: String? = null,
    ) {
        val c = catalog.value
        val e = editor.value.let { it.copy(text = section ?: it.text) }
        if (e.text.isBlank()) {
            notice.value = "empty"
            return
        }
        val v = chosen(e, c)
        if (generate && (v == null || c.busy)) {
            notice.value = "missing_voice"
            return
        }
        if (
            generate &&
                (onlineVoice(c.provider) || authorizedProvider != null) &&
                (authorizedProvider != c.provider || authorizedEndpoint != c.endpoint || !connected.value)
        ) {
            notice.value = if (connected.value) "consent" else "network"
            return
        }
        viewModelScope.launch {
            val normalized = withContext(Dispatchers.Default) { normalize(e, rules.value) }
            if (normalized.isBlank()) {
                notice.value = "empty"
                return@launch
            }
            val format =
                e.format.takeIf { v?.caps?.formats?.contains(it) == true }
                    ?: v?.caps?.formats?.firstOrNull()
                    ?: "wav"
            if (generate && format == "mp3" && normalized.length > (v?.caps?.maxChars ?: 0)) {
                notice.value = "long_mp3"
                return@launch
            }
            val p =
                Project(
                    title =
                        e.text
                            .lineSequence()
                            .firstOrNull { it.isNotBlank() }
                            .orEmpty()
                            .trim()
                            .take(48),
                    original = e.text,
                    normalized = normalized,
                    language = e.language,
                    voiceId = v?.id ?: e.voiceId,
                    provider = c.provider,
                    expression = e.expression.json().toString(),
                    status = if (generate) Status.Queued else Status.Draft,
                    format = format,
                    freshTake = section != null,
                    preparation =
                        listOf(
                                e.prep.numbers,
                                e.prep.abbreviations,
                                e.prep.technical,
                                e.prep.punctuation,
                                e.prep.enabled,
                            )
                            .joinToString(","),
                    endpoint = if (onlineVoice(c.provider)) c.endpoint else "",
                )
            dao.put(p)
            select(p.id)
            if (generate) RenderWorker.schedule(ctx, p) else notice.value = "saved"
        }
    }

    fun select(id: String) {
        active.value = id
        setting("active", id)
    }

    fun load(id: String) {
        viewModelScope.launch { dao.get(id)?.let(::restore) }
    }

    private fun restore(p: Project) {
        val flags = p.preparation.split(",").map { it == "true" }
        val prep =
            if (flags.size >= 4)
                Preparation(flags[0], flags[1], flags[2], flags[3], flags.getOrElse(4) { true })
            else editor.value.prep
        if (onlineVoice(p.provider)) setting("cloudProvider", p.provider)
        text(p.original)
        setEditor {
            it.copy(
                prep = prep,
                language = p.language,
                voiceId = p.voiceId,
                mode = if (p.provider == "offline") Mode.Offline else Mode.Online,
                expression = ExpressionSettings.read(p.expression),
                format = p.format,
            )
        }
        select(p.id)
    }

    fun cancel(id: String) {
        viewModelScope.launch {
            dao.finish(id, Status.Cancelled)
            WorkManager.getInstance(ctx).cancelUniqueWork(id)
        }
    }

    fun duplicate(id: String) {
        viewModelScope.launch {
            val p = dao.get(id) ?: return@launch
            val now = System.currentTimeMillis()
            dao.put(
                p.copy(
                    id = UUID.randomUUID().toString(),
                    title = p.title + " (2)",
                    created = now,
                    modified = now,
                    path = "",
                    duration = 0,
                    status = Status.Draft,
                    timeline = "[]",
                    progress = 0,
                    issue = "",
                )
            )
        }
    }

    fun rename(id: String, s: String) {
        if (s.isNotBlank()) viewModelScope.launch { dao.rename(id, s.trim().take(100)) }
    }

    fun star(id: String) {
        viewModelScope.launch { dao.favorite(id) }
    }

    fun delete(ids: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            ids.forEach {
                dao.finish(it, Status.Cancelled)
                WorkManager.getInstance(ctx).cancelUniqueWork(it)
            }
            ids.chunked(400).forEach { dao.delete(it) }
            // The final name is deterministic even if a worker published during deletion.
            for (id in ids) for (ext in listOf("wav", "mp3")) File(audioDir(ctx), "$id.$ext")
                .delete()
            if (active.value in ids) {
                active.value = ""
                prefs.set("active", "")
            }
        }
    }

    fun clearCache() {
        viewModelScope.launch(Dispatchers.IO) {
            segmentDir(ctx).listFiles { f -> f.extension == "wav" }?.forEach { it.delete() }
            notice.value = "cleared"
        }
    }

    fun rule(original: String, spoken: String, preserve: Boolean) {
        if (original.isNotBlank() && (spoken.isNotBlank() || preserve))
            viewModelScope.launch {
                dao.rule(Rule(original.trim().take(120), spoken.trim().take(200), preserve))
            }
    }

    fun removeRule(s: String) {
        viewModelScope.launch { dao.removeRule(s) }
    }

    fun voiceStar(id: String) {
        viewModelScope.launch {
            val set = stars(prefs.data.first()).toMutableSet()
            if (!set.add(id)) set.remove(id)
            prefs.set("voiceStars", JSONArray(set.toList()).toString())
        }
    }

    fun stars(s: Map<String, String>): Set<String> =
        runCatching {
                JSONArray(s["voiceStars"] ?: "[]").let { a ->
                    (0 until a.length()).map { a.getString(it) }.toSet()
                }
            }
            .getOrDefault(emptySet())
}

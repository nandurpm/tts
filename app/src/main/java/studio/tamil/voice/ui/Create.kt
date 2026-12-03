package studio.tamil.voice.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import studio.tamil.voice.*
import studio.tamil.voice.R
import studio.tamil.voice.data.*
import studio.tamil.voice.domain.*
import studio.tamil.voice.speech.elevenStability

val samples =
    listOf(
        R.string.story to
            "மழை நின்ற பிறகு நிலா வெளியே வந்தாள். வீட்டின் வாசலில் ஒரு சிறிய காகிதப் படகு காத்திருந்தது.",
        R.string.news to
            "சென்னையில் இன்று புதிய நூலகம் திறக்கப்பட்டது. மாணவர்களுக்கான அறிவியல் நிகழ்ச்சிகள் நாளை தொடங்கும்.",
        R.string.ad to
            "உங்கள் கதைக்கு ஒரு குரல் கொடுங்கள். தமிழ் குரல் ஸ்டூடியோவில் இன்றே உங்கள் முதல் உரையை உருவாக்குங்கள்.",
        R.string.lesson to
            "மின்னழுத்தம் என்றால் என்ன? இரண்டு புள்ளிகளுக்கு இடையிலான மின்னிலை வேறுபாடுதான் மின்னழுத்தம்.",
        R.string.devotion to
            "அமைதியான விடியலில் மனதை ஒருமுகப்படுத்துவோம். எல்லா உயிர்களும் நலமுடன் வாழ வேண்டுவோம்.",
        R.string.conversation to
            "இந்த sensor எப்படி வேலை செய்யுது? It detects light. வெளிச்சம் மாறும்போது output மாறும்.",
        R.string.social to
            "ஒரு ரிலேவுக்கு எப்போதும் மின்சாரம் தேவையா? சில ரிலேக்கள் ஒரு சிறிய துடிப்புக்குப் பிறகும் தங்கள் நிலையைத் தக்கவைத்துக் கொள்ளும்.",
    )

@Composable
fun CreateScreen(
    vm: StudioViewModel,
    e: Editor,
    c: Catalog,
    p: Project?,
    choose: () -> Unit,
    render: (String?) -> Unit,
) {
    val voice = remember(e.language, e.text, e.voiceId, c) { vm.chosen(e, c) }
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val prepared by vm.prepared.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val canUndo by vm.undoAvailable.collectAsStateWithLifecycle()
    val canRedo by vm.redoAvailable.collectAsStateWithLifecycle()
    var sheet by rememberSaveable { mutableStateOf("") }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    try {
                        val s =
                            withContext(Dispatchers.IO) {
                                ctx.contentResolver
                                    .openInputStream(uri)
                                    ?.bufferedReader(Charsets.UTF_8)
                                    ?.use { r ->
                                        val b = CharArray(4096)
                                        buildString {
                                            while (true) {
                                                val n = r.read(b)
                                                if (n < 0) break
                                                require(length + n <= TamilText.MAX_SCRIPT)
                                                append(b, 0, n)
                                            }
                                        }
                                    } ?: error("io_error")
                            }
                        vm.text(s.removePrefix("\uFEFF"))
                    } catch (ex: Exception) {
                        vm.notice.value =
                            if (ex is IllegalArgumentException) "file_limit" else "io_error"
                    }
                }
        }
    val stats =
        remember(e.text) {
            Triple(
                e.text.codePointCount(0, e.text.length),
                TamilText.wordCount(e.text),
                e.text.lineSequence().count { it.isNotBlank() },
            )
        }
    val decorator =
        remember(rules) {
            VisualTransformation { input ->
                val styled = buildAnnotatedString {
                    append(input)
                    rules.take(250).forEach { rule ->
                        var i = input.text.indexOf(rule.original)
                        while (i >= 0 && rule.original.isNotEmpty()) {
                            addStyle(
                                SpanStyle(textDecoration = TextDecoration.Underline),
                                i,
                                i + rule.original.length,
                            )
                            i = input.text.indexOf(rule.original, i + rule.original.length)
                        }
                    }
                }
                TransformedText(styled, OffsetMapping.Identity)
            }
        }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            Page {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Header(tr(R.string.studio))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            tr(label(c.provider)),
                            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
                Column {
                    ModeChips(e, vm)
                    Detail(
                        tr(
                            when (c.provider) {
                                "proxy", "gemini", "eleven" -> R.string.cloud_info
                                "demo" -> R.string.demo_info
                                else -> R.string.offline_info
                            }
                        )
                    )
                }
                Panel {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Sub(tr(R.string.workspace)) }
                        Small(tr(R.string.sample)) { sheet = "sample" }
                    }
                    OutlinedTextField(
                        value = e.text,
                        onValueChange = vm::text,
                        modifier = Modifier.fillMaxWidth().testTag("script"),
                        placeholder = { Text(tr(R.string.noscript)) },
                        minLines = 5,
                        maxLines = 12,
                        visualTransformation = decorator,
                        keyboardOptions =
                            KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 29.sp),
                        shape = MaterialTheme.shapes.medium,
                    )
                    Detail(
                        "${stats.first} " +
                            tr(R.string.chars) +
                            " · ${stats.second} " +
                            tr(R.string.words) +
                            " · ${stats.third} " +
                            tr(R.string.paras)
                    )
                    if (stats.second > 0)
                        Detail(
                            "≈ ${(stats.second*60/(135*e.expression[Control.Speed])).roundToInt()} s · " +
                                tr(R.string.estimate)
                        )
                    Row {
                        Small(tr(R.string.undo), canUndo, vm::undo)
                        Small(tr(R.string.redo), canRedo, vm::redo)
                        Small(tr(R.string.edit_tools)) { sheet = "edit" }
                    }
                }
                Panel {
                    Sub(tr(R.string.language))
                    LanguageChips(e.language) { v -> vm.setEditor { it.copy(language = v) } }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Sub(tr(R.string.voice))
                            Detail(
                                voice?.name
                                    ?: tr(if (c.busy) R.string.loading else R.string.missing_voice)
                            )
                        }
                        Small(tr(R.string.choose), click = choose)
                    }
                    if (c.error.isNotEmpty()) {
                        Detail(tr(label(c.error)))
                        Small(tr(R.string.setup)) { sheet = "setup" }
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Sub(tr(R.string.expression))
                            Detail(
                                "${e.expression[Control.Speed]}× · ${e.expression[Control.Pitch].toInt()} st"
                            )
                        }
                        Small(tr(R.string.options)) { sheet = "expression" }
                    }
                    if (voice != null && e.text.length > voice.caps.maxChars)
                        Detail(tr(R.string.chunked))
                }
                Row {
                    Small(tr(R.string.save), e.text.isNotBlank()) { vm.save(false) }
                    Small(tr(R.string.selection), e.text.isNotBlank()) { sheet = "section" }
                }
                if (p != null) {
                    if (p.status == Status.Queued)
                        Panel {
                            Sub(tr(R.string.queued) + " · ${p.progress}%")
                            LinearProgressIndicator(
                                progress = { p.progress / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Small(tr(R.string.cancel)) { vm.cancel(p.id) }
                        }
                    if (p.status == Status.Failed)
                        Panel {
                            Sub(tr(R.string.failed))
                            Detail(tr(label(p.issue)))
                        }
                    if (p.status == Status.Ready) PlayerPanel(p, vm)
                }
            }
        }
        Surface(tonalElevation = 2.dp) {
            Button(
                onClick = { render(null) },
                enabled = e.text.isNotBlank() && voice != null && !c.busy,
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp)
                        .heightIn(min = 52.dp)
                        .testTag("generate"),
            ) {
                Mark("create", color = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(10.dp))
                Text(tr(R.string.generate))
            }
        }
    }
    if (sheet.isNotEmpty())
        Sheet(
            tr(
                when (sheet) {
                    "sample" -> R.string.sample
                    "edit" -> R.string.edit_tools
                    "expression" -> R.string.expression
                    "prepare" -> R.string.prepare
                    "dictionary" -> R.string.dictionary
                    "section" -> R.string.selection
                    else -> R.string.setup
                }
            ),
            { sheet = "" },
        ) {
            when (sheet) {
                "sample" ->
                    samples.forEach { (id, s) ->
                        OutlinedButton(
                            onClick = {
                                vm.text(s)
                                sheet = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tr(id))
                        }
                    }
                "edit" -> {
                    Row {
                        Small(tr(R.string.paste)) {
                            clipboard.getText()?.text?.let(vm::text)
                            sheet = ""
                        }
                        Small(tr(R.string.clear)) {
                            vm.text("")
                            sheet = ""
                        }
                    }
                    Small(tr(R.string.import_text)) {
                        picker.launch(arrayOf("text/plain", "text/*"))
                        sheet = ""
                    }
                    Small(tr(R.string.prepare)) { sheet = "prepare" }
                    Small(tr(R.string.dictionary)) { sheet = "dictionary" }
                    var find by rememberSaveable { mutableStateOf("") }
                    var replace by rememberSaveable { mutableStateOf("") }
                    OutlinedTextField(find, { find = it }, label = { Text(tr(R.string.find)) })
                    OutlinedTextField(
                        replace,
                        { replace = it },
                        label = { Text(tr(R.string.replace_with)) },
                    )
                    Small(tr(R.string.replace), find.isNotEmpty()) {
                        if (find.isNotEmpty()) {
                            val hits =
                                (e.text.length - e.text.replace(find, "").length) / find.length
                            if (
                                e.text.length.toLong() +
                                    hits.toLong() * (replace.length - find.length) <=
                                    TamilText.MAX_SCRIPT
                            )
                                vm.text(e.text.replace(find, replace))
                            else vm.notice.value = "text_limit"
                        }
                        sheet = ""
                    }
                }
                "prepare" -> {
                    Toggle(tr(R.string.auto_prepare), e.prep.enabled) { a ->
                        vm.setEditor { it.copy(prep = it.prep.copy(enabled = a)) }
                    }
                    Toggle(tr(R.string.numbers), e.prep.numbers) { v ->
                        vm.setEditor { it.copy(prep = it.prep.copy(numbers = v)) }
                    }
                    Toggle(tr(R.string.abbrev), e.prep.abbreviations) { v ->
                        vm.setEditor { it.copy(prep = it.prep.copy(abbreviations = v)) }
                    }
                    Toggle(tr(R.string.phonetic), e.prep.technical) { v ->
                        vm.setEditor { it.copy(prep = it.prep.copy(technical = v)) }
                    }
                    Toggle(tr(R.string.punctuation), e.prep.punctuation) { v ->
                        vm.setEditor { it.copy(prep = it.prep.copy(punctuation = v)) }
                    }
                    Sub(tr(R.string.normalized))
                    Text(prepared)
                    if (
                        remember(prepared) {
                            TamilText.segments(prepared, 2000).any {
                                TamilText.wordCount(it.text) > 40
                            }
                        }
                    )
                        Detail(tr(R.string.readability))
                }
                "dictionary" -> Dictionary(vm, rules)
                "section" -> {
                    Detail(tr(R.string.section_desc))
                    var type by rememberSaveable { mutableStateOf("s") }
                    Chips(
                        listOf("s" to tr(R.string.sentence), "p" to tr(R.string.paragraph)),
                        type,
                    ) {
                        type = it
                    }
                    val sections =
                        remember(e.text, type) {
                            if (type == "s") TamilText.segments(e.text, 8000).map { it.text }
                            else e.text.lines().filter { it.isNotBlank() }
                        }
                    var index by remember(e.text, type) { mutableIntStateOf(0) }
                    if (sections.isNotEmpty()) {
                        Detail("${index+1} / ${sections.size}")
                        Text(sections[index])
                        if (sections.size > 1)
                            Slider(
                                index.toFloat(),
                                { index = it.roundToInt() },
                                valueRange = 0f..sections.lastIndex.toFloat(),
                            )
                        Button(
                            onClick = {
                                render(sections[index])
                                sheet = ""
                            },
                            enabled = voice != null,
                        ) {
                            Text(tr(R.string.generate))
                        }
                    }
                }
                "expression" -> Expression(e, voice, vm)
                else -> Setup(c, vm)
            }
        }
}

@Composable
fun Dictionary(vm: StudioViewModel, rules: List<Rule>) {
    var a by rememberSaveable { mutableStateOf("") }
    var b by rememberSaveable { mutableStateOf("") }
    var keep by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        a,
        { a = it.take(120) },
        label = { Text(tr(R.string.original)) },
        placeholder = { Text("சென்னை") },
    )
    OutlinedTextField(
        b,
        { b = it.take(200) },
        enabled = !keep,
        label = { Text(tr(R.string.spoken)) },
        placeholder = { Text("சென்னையை") },
    )
    Toggle(tr(R.string.preserve), keep) { keep = it }
    Button(
        onClick = {
            vm.rule(a, b, keep)
            a = ""
            b = ""
        },
        enabled = a.isNotBlank() && (b.isNotBlank() || keep),
    ) {
        Text(tr(R.string.add))
    }
    rules.forEach { r ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.original + " → " + if (r.preserve) r.original else r.spoken, Modifier.weight(1f))
            Small(tr(R.string.remove)) { vm.removeRule(r.original) }
        }
    }
}

@Composable
fun Expression(e: Editor, v: Voice?, vm: StudioViewModel) {
    val caps = v?.caps
    val x = e.expression
    val formats = caps?.formats.orEmpty()
    val format = e.format.takeIf { it in formats } ?: formats.firstOrNull() ?: "wav"
    if (formats.size > 1) {
        Sub(tr(R.string.format))
        Chips(formats.map { it to it.uppercase() }, format) { f ->
            vm.setEditor { it.copy(format = f) }
        }
    }
    if (format == "mp3") Detail(tr(R.string.mp3_note))
    if (caps?.emotions?.isNotEmpty() == true) {
        Sub(tr(R.string.emotion))
        Chips(caps.emotions.map { it to it }, x.emotion) { a ->
            vm.setEditor { it.copy(expression = x.copy(emotion = a)) }
        }
    }
    if (caps?.styles?.isNotEmpty() == true) {
        Sub(tr(R.string.style))
        Chips(caps.styles.map { it to it }, x.style) { a ->
            vm.setEditor { it.copy(expression = x.copy(style = a)) }
        }
    }
    if (v?.offline == true && caps?.emotions.isNullOrEmpty() && caps?.styles.isNullOrEmpty())
        Detail(tr(R.string.device_controls))
    val controls =
        caps?.controls.orEmpty() +
            if (format == "wav") setOf(Control.Before, Control.After, Control.Paragraph)
            else emptySet()
    for (control in Control.entries.filter { it in controls }) {
        val name =
            when (control) {
                Control.Speed -> tr(R.string.speed)
                Control.Pitch -> tr(R.string.pitch)
                Control.Before -> tr(R.string.before)
                Control.After -> tr(R.string.after)
                Control.Paragraph -> tr(R.string.paragraph_pause)
                Control.Intensity -> tr(R.string.intensity)
                Control.Expressiveness -> tr(R.string.expressiveness)
                Control.Stability -> tr(R.string.stability)
                Control.Similarity -> tr(R.string.similarity)
                Control.Naturalness -> tr(R.string.naturalness)
                Control.Emphasis -> tr(R.string.emphasis)
                Control.Breathiness -> tr(R.string.breathiness)
                Control.Clarity -> tr(R.string.clarity)
                Control.Variation -> tr(R.string.variation)
            }
        val value = x[control]
        if (control == Control.Stability && v?.provider == "ElevenLabs · Eleven v3") {
            Text(name)
            Chips(listOf(
                "0.0" to tr(R.string.eleven_creative),
                "50.0" to tr(R.string.eleven_natural),
                "100.0" to tr(R.string.eleven_robust),
            ), elevenStability(value).toString()) { pick ->
                vm.setEditor {
                    it.copy(expression = it.expression.copy(
                        values = it.expression.values + (Control.Stability to pick.toFloat())
                    ))
                }
            }
            continue
        }
        val unit =
            when (control) {
                Control.Speed -> "×"
                Control.Pitch -> " st"
                Control.Before,
                Control.After,
                Control.Paragraph -> " ms"
                else -> "%"
            }
        val display =
            if (control == Control.Speed) String.format(Locale.ROOT, "%.2f", value)
            else value.roundToInt().toString()
        Text("$name · $display$unit")
        Slider(
            value,
            { raw ->
                val a =
                    if (control == Control.Speed) (raw * 20).roundToInt() / 20f
                    else raw.roundToInt().toFloat()
                vm.setEditor {
                    it.copy(
                        expression =
                            it.expression.copy(values = it.expression.values + (control to a))
                    )
                }
            },
            valueRange = control.low..control.high,
            modifier = Modifier.semanticsLabel(name),
        )
    }
    if (format == "wav")
        Toggle(tr(R.string.normalize_volume), x.normalizeVolume) { a ->
            vm.setEditor { it.copy(expression = x.copy(normalizeVolume = a)) }
        }
}

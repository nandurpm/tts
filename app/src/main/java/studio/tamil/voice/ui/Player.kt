package studio.tamil.voice.ui

import android.content.*
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.*
import androidx.media3.session.*
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.*
import org.json.JSONArray
import studio.tamil.voice.R
import studio.tamil.voice.StudioViewModel
import studio.tamil.voice.audio.PlaybackService
import studio.tamil.voice.data.Project
import studio.tamil.voice.speech.audioDir

fun clock(ms: Long) = String.format(Locale.ROOT, "%d:%02d", ms / 60000, (ms / 1000) % 60)

private data class Cue(val start: Long, val end: Long, val p: Int, val text: String)

@Composable
fun PlayerPanel(p: Project, vm: StudioViewModel) {
    val ctx = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    var controller by remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(ctx) {
        val future =
            MediaController.Builder(
                    ctx,
                    SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java)),
                )
                .buildAsync()
        var alive = true
        future.addListener(
            {
                if (alive)
                    runCatching { future.get() }
                        .onSuccess { controller = it }
                        .onFailure { vm.notice.value = "generation_failed" }
            },
            ContextCompat.getMainExecutor(ctx),
        )
        onDispose {
            alive = false
            controller = null
            MediaController.releaseFuture(future)
        }
    }
    var pos by remember(p.id) { mutableLongStateOf(0) }
    var playing by remember(p.id) { mutableStateOf(false) }
    var loop by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    val file = remember(p.path) { File(audioDir(ctx), p.path) }
    val cues =
        remember(p.timeline) {
            runCatching {
                    JSONArray(p.timeline).let { a ->
                        (0 until a.length()).map { i ->
                            val j = a.getJSONObject(i)
                            Cue(
                                j.getLong("start"),
                                j.getLong("end"),
                                j.getInt("p"),
                                j.getString("text"),
                            )
                        }
                    }
                }
                .getOrDefault(emptyList())
        }
    LaunchedEffect(controller, p.id) {
        val player = controller ?: return@LaunchedEffect
        if (player.currentMediaItem?.mediaId != p.path) {
            player.pause()
            player.setMediaItem(
                MediaItem.Builder()
                    .setMediaId(p.path)
                    .setUri(Uri.fromFile(file))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(p.title)
                            .setArtist("Tamil Voice Studio")
                            .build()
                    )
                    .build()
            )
            player.prepare()
        }
        while (isActive) {
            pos = player.currentPosition.coerceAtLeast(0)
            playing = player.isPlaying
            loop = player.repeatMode == Player.REPEAT_MODE_ONE
            speed = player.playbackParameters.speed
            delay(250)
        }
    }
    val cue =
        cues
            .binarySearch { if (it.end <= pos) -1 else if (it.start > pos) 1 else 0 }
            .takeIf { it >= 0 }
            ?.let(cues::get)
    val peaks by
        produceState(FloatArray(0), p.path) {
            if (p.format == "wav")
                value =
                    withContext(Dispatchers.IO) {
                        runCatching {
                                RandomAccessFile(file, "r").use { f ->
                                    val frames = (f.length() - 44) / 2
                                    FloatArray(64) { i ->
                                        f.seek(44 + 2 * (frames * i / 64))
                                        var peak = 0
                                        repeat(
                                            min(128, (frames - frames * i / 64).toInt())
                                                .coerceAtLeast(0)
                                        ) {
                                            peak =
                                                maxOf(
                                                    peak,
                                                    abs(
                                                        java.lang.Short.reverseBytes(f.readShort())
                                                            .toInt()
                                                    ),
                                                )
                                        }
                                        (peak / 32768f).coerceIn(.03f, 1f)
                                    }
                                }
                            }
                            .getOrDefault(FloatArray(0))
                    }
        }
    Panel {
        Sub(tr(R.string.player))
        Detail(p.title)
        if (peaks.isNotEmpty()) {
            val fg = MaterialTheme.colorScheme.primary
            val bg = MaterialTheme.colorScheme.outlineVariant
            Canvas(Modifier.fillMaxWidth().height(42.dp)) {
                peaks.forEachIndexed { i, a ->
                    val x = (i + .5f) * size.width / peaks.size
                    val amp = a * size.height * .48f
                    drawLine(
                        if (
                            i.toFloat() / peaks.size <= pos.toDouble() / p.duration.coerceAtLeast(1)
                        )
                            fg
                        else bg,
                        Offset(x, size.height / 2 - amp),
                        Offset(x, size.height / 2 + amp),
                        size.width / peaks.size * .48f,
                        StrokeCap.Round,
                    )
                }
            }
        }
        var dragging by remember(p.id) { mutableStateOf<Float?>(null) }
        Slider(
            dragging ?: pos.toFloat().coerceIn(0f, p.duration.coerceAtLeast(1).toFloat()),
            { dragging = it },
            onValueChangeFinished = {
                dragging?.let { controller?.seekTo(it.toLong()) }
                dragging = null
            },
            valueRange = 0f..p.duration.coerceAtLeast(1).toFloat(),
            modifier = Modifier.semanticsLabel(tr(R.string.seek)),
        )
        Detail(clock(pos) + " / " + clock(p.duration))
        Row {
            Small(tr(R.string.rewind)) { controller?.seekBack() }
            Button(
                enabled = controller != null,
                onClick = {
                    controller?.let {
                        if (it.isPlaying) it.pause()
                        else {
                            if (it.playbackState == Player.STATE_ENDED) it.seekTo(0)
                            it.play()
                        }
                    }
                },
            ) {
                Text(tr(if (playing) R.string.pause else R.string.play))
            }
            Small(tr(R.string.forward)) { controller?.seekForward() }
        }
        Row {
            Small(tr(R.string.play_speed) + " ${speed}×") {
                val rates = listOf(.75f, 1f, 1.25f, 1.5f, 2f)
                controller?.setPlaybackSpeed(rates[(rates.indexOf(speed) + 1) % rates.size])
            }
            Small(tr(R.string.loop) + (if (loop) " ✓" else "")) {
                controller?.repeatMode =
                    if (loop) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            }
        }
        if (settings["highlight"] != "false" && cue != null)
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    cue.text,
                    Modifier.fillMaxWidth().padding(12.dp),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        if (cues.map { it.p }.distinct().size > 1)
            Row {
                Small(tr(R.string.prev_p)) {
                    controller?.seekTo(cues.firstOrNull { it.p == (cue?.p ?: 0) - 1 }?.start ?: 0)
                }
                Small(tr(R.string.next_p)) {
                    cues.firstOrNull { it.p > (cue?.p ?: 0) }?.let { controller?.seekTo(it.start) }
                }
            }
        FileActions(p.title, p.path, p.format, vm)
    }
}

@Composable
fun FileActions(name: String, path: String, format: String, vm: StudioViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = File(audioDir(ctx), path)
    val mime = if (format == "mp3") "audio/mpeg" else "audio/wav"
    val export =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
            if (uri != null)
                scope.launch {
                    try {
                        studio.tamil.voice.audio.exportAudio(ctx.contentResolver, file, uri)
                        vm.notice.value = "exported"
                    } catch (e: Exception) {
                        vm.notice.value = "io_error"
                    }
                }
        }
    val title = tr(R.string.share)
    Row {
        OutlinedButton(
            onClick = {
                export.launch(
                    name.replace(Regex("[^\\p{L}\\p{M}\\p{N} _-]"), " ").take(48) + "." + format
                )
            }
        ) {
            Text(tr(R.string.export) + " " + format.uppercase())
        }
        Spacer(Modifier.width(8.dp))
        Small(title) {
            runCatching {
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".audio", file)
                    val intent =
                        Intent(Intent.ACTION_SEND)
                            .setType(mime)
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.clipData = ClipData.newRawUri("Audio", uri)
                    ctx.startActivity(Intent.createChooser(intent, title))
                }
                .onFailure { vm.notice.value = "io_error" }
        }
    }
}

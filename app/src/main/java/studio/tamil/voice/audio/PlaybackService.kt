package studio.tamil.voice.audio

import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import java.io.File
import studio.tamil.voice.speech.audioDir

class PlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private val handler = Handler(Looper.getMainLooper())
    private val bookmark by lazy { getSharedPreferences("playback", MODE_PRIVATE) }
    private val tick =
        object : Runnable {
            override fun run() {
                if (player.isPlaying) save()
                handler.postDelayed(this, 4000)
            }
        }

    private fun save() {
        player.currentMediaItem
            ?.mediaId
            ?.takeIf { it.isNotBlank() }
            ?.let {
                bookmark
                    .edit()
                    .putString("id", it)
                    .putLong("position", player.currentPosition)
                    .apply()
            }
    }

    override fun onCreate() {
        super.onCreate()
        player =
            ExoPlayer.Builder(this)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(10000)
                .build()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            true,
        )
        player.setHandleAudioBecomingNoisy(true)
        val file = bookmark.getString("id", null)?.let { File(audioDir(this), it) }
        if (file != null && file.isFile) {
            player.setMediaItem(
                MediaItem.Builder()
                    .setMediaId(file.name)
                    .setUri(android.net.Uri.fromFile(file))
                    .build(),
                bookmark.getLong("position", 0),
            )
            player.prepare()
        }
        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    save()
                }
            }
        )
        session = MediaSession.Builder(this, player).build()
        handler.post(tick)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        save()
        session.release()
        player.release()
        super.onDestroy()
    }
}

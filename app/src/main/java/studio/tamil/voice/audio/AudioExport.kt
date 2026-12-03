package studio.tamil.voice.audio

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The system document picker grants write access only to the selected destination. */
suspend fun exportAudio(resolver: ContentResolver, source: File, destination: Uri) =
    withContext(Dispatchers.IO) {
        source.inputStream().use { input ->
            val output =
                resolver.openOutputStream(destination, "wt")
                    ?: throw java.io.IOException("io_error")
            output.use { input.copyTo(it) }
        }
    }

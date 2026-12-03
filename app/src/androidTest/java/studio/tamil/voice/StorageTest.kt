package studio.tamil.voice

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import studio.tamil.voice.data.*

@RunWith(AndroidJUnit4::class)
class StorageTest {
    @Test
    fun renameCancelDeleteAndRejectLateWorker() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(ctx, StudioDatabase::class.java).build()
        try {
            val dao = db.dao()
            val p = Project(title = "தமிழ்", original = "வணக்கம்", status = Status.Queued)
            dao.put(p)
            dao.rename(p.id, "New title")
            assertEquals("New title", dao.get(p.id)?.title)
            assertEquals(1, dao.finish(p.id, Status.Cancelled))
            assertEquals(0, dao.ready(p.id, "late.wav", 100, "[]"))
            dao.delete(listOf(p.id))
            assertNull(dao.get(p.id))
        } finally {
            db.close()
        }
    }

    @Test
    fun exportCopiesTheOriginalBytes() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val source = java.io.File.createTempFile("source", ".wav", ctx.cacheDir)
        val output = java.io.File.createTempFile("export", ".wav", ctx.cacheDir)
        try {
            val payload = ByteArray(75000) { (it % 251).toByte() }
            source.writeBytes(payload)
            studio.tamil.voice.audio.exportAudio(
                ctx.contentResolver,
                source,
                android.net.Uri.fromFile(output),
            )
            assertArrayEquals(payload, output.readBytes())
        } finally {
            source.delete()
            output.delete()
        }
    }
}

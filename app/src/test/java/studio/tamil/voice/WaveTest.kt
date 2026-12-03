package studio.tamil.voice

import java.nio.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import studio.tamil.voice.audio.Wave

class WaveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun resampleAndJoinWithExactBoundaries() {
        val src = temp.newFile()
        val count = 1600
        val b = ByteBuffer.allocate(44 + count * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray())
            .putInt(36 + count * 2)
            .put("WAVEfmt ".toByteArray())
            .putInt(16)
            .putShort(1)
            .putShort(1)
            .putInt(16000)
            .putInt(32000)
            .putShort(2)
            .putShort(16)
            .put("data".toByteArray())
            .putInt(count * 2)
        repeat(count) { b.putShort(2048) }
        src.writeBytes(b.array())
        val result = temp.newFile()
        Wave(result).use { w ->
            w.append(src)
            assertEquals(100L, w.millis)
            w.silence(120)
            w.append(src)
            w.finish(true)
            assertEquals(320L, w.millis)
        }
        val out = ByteBuffer.wrap(result.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(result.length() - 44, out.getInt(40).toLong())
        assertEquals(24000, out.getInt(24))
        assertEquals(8192, out.getShort(44).toInt())
        assertEquals(0, out.getShort(44 + 2400 * 2).toInt())
    }

    @Test
    fun invalidAudioRejected() {
        val bad = temp.newFile().apply { writeText("not a wave") }
        Wave(temp.newFile()).use {
            assertThrows(IllegalArgumentException::class.java) { it.append(bad) }
        }
    }
}

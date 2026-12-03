package studio.tamil.voice.audio

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Normalize segment sample rates before joining, never concatenate RIFF containers. */
class Wave(private val file: File) : Closeable {
    private val out = RandomAccessFile(file, "rw")

    companion object {
        const val RATE = 24000
        const val MAX_BYTES = 360_000_000L
    }

    init {
        out.setLength(0)
        out.write(ByteArray(44))
    }

    var frames = 0L
        private set

    val millis
        get() = frames * 1000 / RATE

    private var peak = 0

    fun silence(ms: Int) {
        val size = ms.coerceIn(0, 5000) * RATE / 1000
        check(frames * 2 + size * 2 <= MAX_BYTES) { "audio_limit" }
        out.write(ByteArray(size * 2))
        frames += size
    }

    fun append(input: File) {
        require(input.length() in 44..(24L * 1024 * 1024)) { "unsupported_audio" }
        val b = ByteBuffer.wrap(input.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        fun tag() = ByteArray(4).also { b.get(it) }.toString(Charsets.US_ASCII)
        require(tag() == "RIFF")
        b.int
        require(tag() == "WAVE")
        var channels = 0
        var rate = 0
        var bits = 0
        var encoding = 0
        while (b.remaining() >= 8) {
            val kind = tag()
            val length = b.int
            require(length >= 0 && length <= b.remaining())
            val from = b.position()
            when (kind) {
                "fmt " -> {
                    require(length >= 16)
                    encoding = b.short.toInt()
                    channels = b.short.toInt()
                    rate = b.int
                    b.int
                    b.short
                    bits = b.short.toInt()
                }
                "data" -> {
                    require(
                        encoding == 1 &&
                            channels in 1..2 &&
                            bits in setOf(8, 16) &&
                            rate in 8000..96000
                    ) {
                        "unsupported_audio"
                    }
                    val stride = channels * bits / 8
                    val count = length / stride
                    require(count > 0)
                    fun sample(index: Int): Int {
                        var sum = 0
                        for (ch in 0 until channels) {
                            val at = from + index * stride + ch * bits / 8
                            sum +=
                                if (bits == 16) b.getShort(at).toInt()
                                else ((b.get(at).toInt() and 255) - 128) * 256
                        }
                        return sum / channels
                    }
                    val total = (count.toLong() * RATE / rate).toInt()
                    require((frames + total) * 2 <= MAX_BYTES) { "audio_limit" }
                    val buffer = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until total) {
                        val pos = i.toLong() * rate
                        val a = (pos / RATE).toInt().coerceAtMost(count - 1)
                        val frac = (pos % RATE).toDouble() / RATE
                        val value =
                            (sample(a) * (1 - frac) + sample(min(a + 1, count - 1)) * frac)
                                .roundToInt()
                        peak = max(peak, abs(value))
                        buffer.putShort(value.toShort())
                        if (!buffer.hasRemaining()) {
                            out.write(buffer.array())
                            buffer.clear()
                        }
                    }
                    out.write(buffer.array(), 0, buffer.position())
                    frames += total
                    return
                }
            }
            b.position((from + length + (length and 1)).coerceAtMost(b.limit()))
        }
        error("unsupported_audio")
    }

    fun finish(normalize: Boolean) {
        require(frames > 0)
        if (normalize && peak > 0) {
            val gain = min(4.0, 30000.0 / peak)
            val block = ByteArray(16384)
            var pos = 44L
            while (pos < out.length()) {
                out.seek(pos)
                val n = out.read(block)
                val buf = ByteBuffer.wrap(block, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n step 2) buf.putShort(
                    i,
                    (buf.getShort(i) * gain).roundToInt().coerceIn(-32768, 32767).toShort(),
                )
                out.seek(pos)
                out.write(block, 0, n)
                pos += n
            }
        }
        out.seek(0)
        fun le(n: Int) {
            out.writeInt(Integer.reverseBytes(n))
        }
        fun short(n: Int) {
            out.writeShort(java.lang.Short.reverseBytes(n.toShort()).toInt())
        }
        out.writeBytes("RIFF")
        le((frames * 2 + 36).toInt())
        out.writeBytes("WAVEfmt ")
        le(16)
        short(1)
        short(1)
        le(RATE)
        le(RATE * 2)
        short(2)
        short(16)
        out.writeBytes("data")
        le((frames * 2).toInt())
        out.fd.sync()
    }

    override fun close() = out.close()
}

/** Wrap mono PCM16 in a standard WAV header without recompressing the provider output. */
internal fun writePcmWave(destination: File, pcm: ByteArray, sampleRate: Int = Wave.RATE) {
    require(pcm.isNotEmpty() && pcm.size % 2 == 0) { "unsupported_audio" }
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + pcm.size)
    header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
    header.putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
    header.putShort(2).putShort(16)
    header.put("data".toByteArray(Charsets.US_ASCII)).putInt(pcm.size)
    destination.outputStream().use {
        it.write(header.array())
        it.write(pcm)
    }
}

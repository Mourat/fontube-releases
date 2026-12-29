package app.fontube

import android.media.MediaCodec
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Samples in one frame of AAC */
private const val FRAME = 1024
/** Frames with which the encoder of Android begins before the sound itself */
private const val EARLY = 2

/**
 * A TV that takes its video from the phone (Relay.kt) plays one sound. So the pieces of the original become quiet and get the Russian
 * voice over them, each when the TV asks for it.
 * @param voice the whole voice, removed at the end
 * @param original and spoken: the volumes, 0 to 1
 */
class TvVoice(private val voice: File, private val original: Float, private val spoken: Float) : Closeable {
    private class Frames(rate: Int, channels: Int) : Dubbing.Encoder(rate, channels) {
        val ready = ArrayDeque<ByteArray>()
        override fun onFrame(data: ByteBuffer, info: MediaCodec.BufferInfo) {
            ready += ByteArray(info.size).also { data.position(info.offset); data.get(it) }
        }
        fun drainAll() { do { val before = ready.size; drain(30_000) } while (ready.size > before) }
    }

    /** One encoder goes on from piece to piece, so nothing is heard where they meet */
    private var encoder: Frames? = null
    private var speech: Dubbing.Sound? = null
    private var russian: Dubbing.Resampled? = null
    /** Places in the video, in samples: what was read, and what was given to the TV */
    private var read = 0L
    private var given = 0L
    private var early = 0
    private var number = 0

    /**
     * @param piece of the original, behind the start of its file
     * @param from and to: its place in the video, in seconds
     * @return the same piece with the voice, for the same start of the file
     */
    @Synchronized
    fun mix(piece: File, from: Double, to: Double, isLast: Boolean): ByteArray = Dubbing.Sound(piece).use { sound ->
        // The first samples tell the real rate, the file may name half of it
        var samples = sound.read() ?: error("The original has no sound")
        val rate = sound.rate
        val channels = sound.channels
        val track = Fragment.trackOf(piece)
        val start = (from * rate).roundToLong()
        if (encoder == null || abs(start - read) > rate / 10) seek(start, rate, channels)

        val mixed = ShortArray(((to * rate).roundToLong() - read).toInt().coerceAtLeast(0) * channels)
        var place = 0
        for (i in mixed.indices step channels) {
            if (place >= samples.size) { samples = sound.read() ?: ShortArray(0); place = 0 }
            val word = russian!!.next() * spoken
            for (channel in 0 until channels) {
                val sample = if (place < samples.size) samples[place++].toInt() else 0
                mixed[i + channel] = (sample * original + word).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
        read += mixed.size / channels
        val frames = encoder!!
        frames.write(mixed)
        if (isLast) frames.finish() else frames.drainAll()
        while (early > 0 && frames.ready.isNotEmpty()) { frames.ready.removeFirst(); early-- }

        Fragment.make(track, ++number, given, rate, frames.ready.toList()).also {
            given += frames.ready.size * FRAME.toLong()
            frames.ready.clear()
            if (isLast) stop()
        }
    }

    private fun seek(start: Long, rate: Int, channels: Int) {
        stop()
        encoder = Frames(rate, channels)
        speech = Dubbing.Sound(voice, start.toDouble() / rate).also { russian = Dubbing.Resampled(it, rate) }
        read = start
        given = start
        early = EARLY
    }

    private fun stop() {
        encoder?.close()
        speech?.close()
        encoder = null
        speech = null
        russian = null
    }

    @Synchronized
    override fun close() {
        stop()
        voice.delete()
    }

    /** A piece of a fragmented MP4 file with sound */
    private object Fragment {
        class Track(val id: Int, val timescale: Int)

        /** @param file begins with the description of its only track */
        fun trackOf(file: File): Track {
            val bytes = file.inputStream().use { it.readNBytesOf(4096) }
            fun find(name: String) = (0..bytes.size - 24).first { i -> name.indices.all { bytes[i + it] == name[it].code.toByte() } } + 4
            val data = ByteBuffer.wrap(bytes)
            // Behind the version and two times, which are longer in version 1
            fun number(at: Int) = data.getInt(at + if (bytes[at].toInt() == 1) 20 else 12)
            return Track(number(find("tkhd")), number(find("mdhd")))
        }

        private fun java.io.InputStream.readNBytesOf(count: Int): ByteArray {
            val into = ByteArray(count)
            var size = 0
            while (size < count) { val more = read(into, size, count - size); if (more < 0) break; size += more }
            return into.copyOf(size)
        }

        /** @param start in samples */
        fun make(track: Track, number: Int, start: Long, rate: Int, frames: List<ByteArray>): ByteArray {
            fun head(offset: Int) = box("moof",
                box("mfhd", ints(0, number)),
                box("traf",
                    // The place counts from here. Each frame has the same length and can be played alone
                    box("tfhd", ints(0x020028, track.id, (FRAME.toLong() * track.timescale / rate).toInt(), 0x02000000)),
                    box("tfdt", ints(0x01000000), ByteBuffer.allocate(8).putLong(start * track.timescale / rate).array()),
                    box("trun", ints(0x000201, frames.size, offset), ints(*frames.map { it.size }.toIntArray()))))
            return head(head(0).size + 8) + box("mdat", *frames.toTypedArray())
        }

        private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

        private fun box(name: String, vararg parts: ByteArray) = ByteArrayOutputStream().apply {
            write(ints(8 + parts.sumOf { it.size }))
            write(name.toByteArray())
            parts.forEach(::write)
        }.toByteArray()
    }
}

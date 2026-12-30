package app.fontube

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import org.json.JSONArray
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Other players know no voice beside a video, only tracks of sound. So the voice and the quiet original become one
 * more track, as in a dubbed film. It is made once, in the background.
 */
object Dubbing {
    /** As the player of the app has it: `voiceOverOriginalVolume` in the settings */
    private const val ORIGINAL = 0.15f
    private const val BITRATE = 128_000
    private const val WAIT = 10_000L
    private val later = Executors.newSingleThreadExecutor()

    /** Videos that got no track, until the next start of the app */
    private val failed = Collections.synchronizedSet(mutableSetOf<String>())

    private fun voice(context: Context, id: String) = Offline.file(context, "video-$id.mp3")

    private fun video(context: Context, id: String) = Offline.file(context, "video-$id.video.mp4")

    /** As src/android/offline/captions.js keeps them */
    private fun captions(context: Context, id: String): List<Film.Captions> {
        val all = Offline.file(context, "video-$id.captions.json").takeIf(File::exists)?.let { JSONArray(it.readText()) } ?: return emptyList()
        return List(all.length(), all::getJSONObject).map { one ->
            val cues = one.getJSONArray("cues")
            Film.Captions(one.getString("label"), one.getString("language"), List(cues.length(), cues::getJSONArray).map { Film.Cue(it.getInt(0), it.getInt(1), it.getString(2)) })
        }
    }

    /** Other players find the original sound in the video, and the track of the voice when there is a voice */
    private fun hasSounds(context: Context, id: String): Boolean {
        val voice = voice(context, id)
        val video = video(context, id)
        return Film.tracks(video).count { it == Film.SOUND } >= (if (voice.exists()) 2 else 1) && video.lastModified() >= voice.lastModified()
    }

    private fun hasCaptions(context: Context, id: String) = runCatching { captions(context, id).size }.getOrDefault(0) == Film.tracks(video(context, id)).count { it == Film.TEXT }

    /** Other players can open the video with all that was loaded for it */
    fun isReady(context: Context, id: String) = hasSounds(context, id) && hasCaptions(context, id)

    fun isExpected(context: Context, id: String) = voice(context, id).exists() && id !in failed && !hasSounds(context, id)

    /** @param seconds the length of the video, only for the progress @param language of the voice @param onProgress in percent, for every 10 s of the sound @param then in the same background thread, also without a track */
    fun prepare(context: Context, id: String, seconds: Double, language: String, onProgress: (Int) -> Unit = {}, then: () -> Unit = {}) = later.execute {
        if (!isReady(context, id)) {
            runCatching { make(context, id, language) { if (seconds > 0) onProgress((it * 100 / seconds).toInt().coerceAtMost(99)) } }.onFailure {
                Log.w("FonTube", "The file for other players has no track of the voice: $id", it)
                failed += id
            }
            VideoFolder.tellOfChange(context)
        }
        then()
    }

    private fun make(context: Context, id: String, language: String, onProgress: (Double) -> Unit) {
        val sound = Offline.file(context, "video-$id.sound.mp4")
        val isDubbed = hasSounds(context, id)
        // At once with the original sound alone, the track of the voice takes minutes
        if (Film.tracks(video(context, id)).isEmpty()) Film.finish(video(context, id), sound)
        addCaptions(context, id)
        if (isDubbed || !voice(context, id).exists()) return
        val track = Offline.file(context, "video-$id.russian.m4a")
        if (track.exists() && track.lastModified() >= voice(context, id).lastModified()) {
            Film.finish(video(context, id), sound, track, language)
            addCaptions(context, id)
            track.delete()
            return
        }
        val unfinished = File(context.cacheDir, "${track.name}.part")
        try {
            mix(sound, voice(context, id), unfinished, onProgress)
            // The user may have removed the video meanwhile
            if (voice(context, id).exists()) {
                Film.finish(video(context, id), sound, unfinished, language)
                addCaptions(context, id)
            }
        } finally {
            unfinished.delete()
        }
    }

    /** The video is worth more than its subtitles: an error in them stops nothing */
    private fun addCaptions(context: Context, id: String) {
        if (!hasCaptions(context, id)) runCatching { Film.addCaptions(video(context, id), captions(context, id)) }
            .onFailure { Log.w("FonTube", "The file for other players has no subtitles: $id", it) }
    }

    private fun mix(original: File, voice: File, into: File, onProgress: (Double) -> Unit) {
        Sound(original).use { sound ->
            Sound(voice).use { speech ->
                // The first piece tells the real rate, the file may name half of it
                var piece = sound.read() ?: error("The original has no sound")
                Track(into, sound.rate, sound.channels).use { track ->
                    val voiced = Resampled(speech, sound.rate)
                    var told = 0.0
                    while (true) {
                        for (i in piece.indices step sound.channels) {
                            val spoken = voiced.next()
                            for (j in i until minOf(i + sound.channels, piece.size)) {
                                piece[j] = (piece[j] * ORIGINAL + spoken).toInt().coerceIn(-32768, 32767).toShort()
                            }
                        }
                        track.write(piece)
                        if (track.seconds > told + 10) { told = track.seconds; onProgress(told) }
                        piece = sound.read() ?: break
                    }
                    track.finish()
                }
            }
        }
    }

    /** The sound of a file, decoded piece by piece */
    class Sound(file: File, from: Double = 0.0) : Closeable {
        private val source = MediaExtractor()
        private val decoder: MediaCodec
        private val info = MediaCodec.BufferInfo()
        private var isFed = false
        private var isOver = false
        var rate: Int
            private set
        var channels: Int
            private set

        init {
            source.setDataSource(file.path)
            source.selectTrack(0)
            if (from > 0) source.seekTo((from * 1_000_000).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val format = source.getTrackFormat(0)
            rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder.configure(format, null, null, 0)
            decoder.start()
        }

        // Each sound has a thread: a call of MediaCodec mostly waits, and one after another they take three times as long
        private val pieces = ArrayBlockingQueue<Result<ShortArray?>>(64)
        private val worker = thread(name = "Dubbing") {
            try {
                do {
                    val piece = runCatching(::decode)
                    pieces.put(piece)
                } while (piece.getOrNull() != null)
            } catch (_: InterruptedException) { /* closed before its end */ }
        }

        /** @return the samples of all channels in turn, null at the end */
        fun read(): ShortArray? = pieces.take().getOrThrow()

        private fun decode(): ShortArray? {
            while (!isOver) {
                // All that it takes, so that it never waits for the next one
                while (!isFed) {
                    val input = decoder.dequeueInputBuffer(0)
                    if (input < 0) break
                    val size = source.readSampleData(decoder.getInputBuffer(input)!!, 0)
                    isFed = size < 0
                    decoder.queueInputBuffer(input, 0, maxOf(size, 0), maxOf(source.sampleTime, 0), if (isFed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    source.advance()
                }
                val output = decoder.dequeueOutputBuffer(info, WAIT)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (output >= 0) {
                    val samples = ShortArray(info.size / 2)
                    // From the offset to the limit
                    decoder.getOutputBuffer(output)!!.order(ByteOrder.nativeOrder()).asShortBuffer().get(samples)
                    decoder.releaseOutputBuffer(output, false)
                    isOver = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (samples.isNotEmpty()) return samples
                }
            }
            return null
        }

        override fun close() {
            worker.interrupt()
            worker.join()
            decoder.release()
            source.release()
        }
    }

    /** A voice as one channel in another rate, silent after its end */
    class Resampled(private val sound: Sound, private val rate: Int) {
        private var piece: ShortArray? = ShortArray(0)
        private var place = 0
        private var before = 0f
        private var after = 0f
        private var position = 1.0

        // shortcut: straight lines between the samples, a real filter when a voice sounds harsh
        fun next(): Float {
            while (position >= 1) {
                before = after
                after = read()
                position--
            }
            val sample = before + (after - before) * position.toFloat()
            position += sound.rate.toDouble() / rate
            return sample
        }

        private fun read(): Float {
            if (place >= (piece ?: return 0f).size) {
                piece = sound.read()
                place = 0
            }
            val samples = piece ?: return 0f
            var sum = 0f
            val end = minOf(place + sound.channels, samples.size)
            for (i in place until end) sum += samples[i]
            val count = end - place
            place = end
            return sum / count
        }
    }

    /** An AAC file with one track */
    private class Track(file: File, rate: Int, channels: Int) : Encoder(rate, channels) {
        private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var track = -1

        override fun onFormat(format: MediaFormat) {
            track = muxer.addTrack(format)
            muxer.start()
        }

        override fun onFrame(data: ByteBuffer, info: MediaCodec.BufferInfo) = muxer.writeSampleData(track, data, info)

        override fun finish() {
            super.finish()
            muxer.stop()
        }

        override fun close() {
            super.close()
            // It complains when nothing was written, and would hide the real error
            runCatching { muxer.release() }
        }
    }

    /** Samples to AAC */
    abstract class Encoder(private val rate: Int, private val channels: Int) : Closeable {
        private val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val info = MediaCodec.BufferInfo()
        private var written = 0L
        val seconds get() = written.toDouble() / rate

        init {
            encoder.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
        }

        protected open fun onFormat(format: MediaFormat) {}
        protected abstract fun onFrame(data: ByteBuffer, info: MediaCodec.BufferInfo)

        fun write(samples: ShortArray) {
            var from = 0
            while (from < samples.size) {
                val input = encoder.dequeueInputBuffer(0)
                if (input < 0) { drain(WAIT); continue }
                val buffer = encoder.getInputBuffer(input)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val count = minOf(buffer.remaining() / channels * channels, samples.size - from)
                buffer.put(samples, from, count)
                encoder.queueInputBuffer(input, 0, count * 2, written * 1_000_000 / rate, 0)
                written += count / channels
                from += count
                drain(0)
            }
        }

        open fun finish() {
            var input = encoder.dequeueInputBuffer(0)
            while (input < 0) { drain(WAIT); input = encoder.dequeueInputBuffer(0) }
            encoder.queueInputBuffer(input, 0, 0, written * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) drain(WAIT)
        }

        /** Hands over what the encoder has ready */
        protected fun drain(firstWait: Long) {
            var wait = firstWait
            while (true) {
                val output = encoder.dequeueOutputBuffer(info, wait)
                // Waiting for one more each time made it several times slower
                wait = 0
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onFormat(encoder.outputFormat)
                } else if (output >= 0) {
                    // The description of the sound is in the format too
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        onFrame(encoder.getOutputBuffer(output)!!, info)
                    }
                    encoder.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else return
            }
        }

        override fun close() = encoder.release()
    }
}

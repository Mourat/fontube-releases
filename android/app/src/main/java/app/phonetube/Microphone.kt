package app.phonetube

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64

private const val RATE = 16_000
private const val SECOND = RATE * 2
/** Holds what is heard while the page waits for an answer */
private const val KEPT_SECONDS = 20

/** The sound around, to find out which song plays. It is not written to a file. */
class Microphone {
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission") // MainActivity asks for it before
    @Synchronized
    fun start() {
        stop()
        // This source has no filter that takes the music for noise
        val new = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, KEPT_SECONDS * SECOND)
        recorder = new
        check(new.state == AudioRecord.STATE_INITIALIZED) { "No microphone" }
        new.startRecording()
    }

    /** The next seconds, as 16-bit samples */
    fun read(seconds: Int): String {
        val sound = ByteArray(seconds * SECOND)
        var length = 0
        while (length < sound.size) {
            // Not one long reading: the recorder must not be released during it
            val count = synchronized(this) { checkNotNull(recorder) { "Stopped" }.read(sound, length, sound.size - length, AudioRecord.READ_NON_BLOCKING) }
            check(count >= 0) { "The microphone gave the error $count" }
            length += count
            if (count == 0) Thread.sleep(50)
        }
        return Base64.encodeToString(sound, Base64.NO_WRAP)
    }

    @Synchronized
    fun stop() {
        recorder?.release()
        recorder = null
    }
}

package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Records speech as 16 kHz mono 16-bit PCM (what speech models read) until the speaker stops: a pause after
 * speech ends it, as does [stop] or the time limit. Needs the microphone permission.
 */
class Recorder {
    @Volatile private var stopped = false

    /** Ends the recording (what was said so far is kept). */
    fun stop() {
        stopped = true
    }

    /**
     * Records; [onLevel] gets the loudness (dB, about 0–90) every 20 ms and [onSpeech] fires when speech
     * starts. With [onPhrase], each phrase (speech up to a short pause, 1.5 s or more) goes there as a WAV
     * while recording goes on, for text as you speak; the result is then only the rest. Returns a WAV
     * file, or null when nothing (more) was said.
     */
    @SuppressLint("MissingPermission")
    suspend fun record(onLevel: (Float) -> Unit = {}, onSpeech: () -> Unit = {}, onPhrase: ((ByteArray) -> Unit)? = null): ByteArray? = withContext(Dispatchers.IO) {
        val rate = 16_000
        val frame = rate / 50 // 20 ms
        val size = max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), frame * 2 * 4)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("the microphone is busy")
        }
        val pcm = ByteArrayOutputStream()
        val buf = ShortArray(frame)
        val bytes = ByteBuffer.allocate(frame * 2).order(ByteOrder.LITTLE_ENDIAN)
        var noise = 0.0
        var frames = 0
        var speech = false
        var quiet = 0
        // Where the phrase being spoken starts in pcm, and whether it has speech yet.
        var phraseStart = 0
        var phraseFrames = 0
        var phraseSpeech = false
        try {
            rec.startRecording()
            while (currentCoroutineContext().isActive && !stopped) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) continue
                bytes.clear()
                for (i in 0 until n) bytes.putShort(buf[i])
                pcm.write(bytes.array(), 0, n * 2)
                var sum = 0.0
                for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                val rms = sqrt(sum / n)
                onLevel((20 * log10(max(rms, 1.0))).toFloat())
                frames++
                // The first 300 ms set the room's noise level; speech is well above it.
                if (frames <= 15) {
                    noise = max(noise, rms)
                    continue
                }
                val loud = rms > max(noise * 2.5, 400.0)
                phraseFrames++
                if (loud) phraseSpeech = true
                // A short pause after a phrase of 1.5 s or more: send it on.
                if (onPhrase != null && phraseSpeech && !loud && quiet == 24 && phraseFrames >= 75) {
                    val all = pcm.toByteArray()
                    onPhrase(wav(all.copyOfRange(phraseStart, all.size), rate))
                    phraseStart = all.size
                    phraseFrames = 0
                    phraseSpeech = false
                }
                if (loud) {
                    quiet = 0
                    if (!speech) {
                        speech = true
                        onSpeech()
                    }
                } else {
                    quiet++
                }
                when {
                    speech && quiet >= 75 -> break // 1.5 s of quiet after speaking
                    !speech && frames >= 400 -> break // 8 s and nothing said
                    frames >= 50 * 90 -> break // 90 s at most
                }
            }
        } finally {
            rec.stop()
            rec.release()
        }
        if (!speech && !stopped) return@withContext null
        if (onPhrase != null && !phraseSpeech) return@withContext null
        val all = pcm.toByteArray()
        wav(all.copyOfRange(phraseStart, all.size), rate)
    }

    private fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }
}

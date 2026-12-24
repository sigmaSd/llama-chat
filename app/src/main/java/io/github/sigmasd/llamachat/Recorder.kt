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
 * Tells speech from the room, by each 20 ms frame's loudness (RMS). The room is the quietest of the last 3 s, not
 * how the recording starts: someone who speaks as soon as they tap the mic, or the tap itself, isn't the room.
 */
class SpeechFinder {
    private val levels = ArrayList<Double>()
    val frames get() = levels.size

    /** The room's loudness at frame [end]: what a tenth of the 3 s before it is under (not the zeros a mic can start with). */
    private fun room(end: Int): Double {
        val last = levels.subList(max(0, end - 150), end).filter { it >= 1 }.sorted()
        return if (last.isEmpty()) 0.0 else last[last.size / 10]
    }

    /**
     * Takes a frame; whether it's speech. One loud frame isn't (a click, a finger on the phone): 3 of the last 5 are.
     * Once [speaking], softer is enough, so that a voice that drops isn't a pause in the middle of a word.
     */
    fun add(rms: Double, speaking: Boolean = false): Boolean {
        levels += rms
        return loud(frames, if (speaking) max(room(frames) * 2.5, 150.0) else max(room(frames) * 3, 300.0))
    }

    private fun loud(end: Int, bar: Double) = levels.subList(max(0, end - 5), end).count { it > bar } >= 3

    /**
     * Whether something was said since frame [from], looking back once it's all heard: what [add] couldn't tell yet at
     * the start, and softer words. With [unsure], a room too loud to tell counts as speech.
     */
    fun saidSince(from: Int, unsure: Boolean): Boolean {
        // The quietest 3 s end anywhere after [from], so that a word right at the start is held against what followed.
        val room = (from + 5..frames step 5).minOfOrNull { room(it) } ?: return false
        val bar = max(room * 2, 150.0).let { if (unsure) minOf(it, 500.0) else it }
        return (from + 5..frames).any { loud(it, bar) }
    }
}

/**
 * Records speech as 16 kHz mono 16-bit PCM (what speech models read) until the speaker stops: a pause after
 * speech ends it, as does [stop] or the time limit. Needs the microphone permission.
 */
class Recorder {
    /** Ended by [stop], rather than by a pause. */
    @Volatile var stopped = false
        private set

    /** Ends the recording (what was said so far is kept), 0.24 s later: a tap often comes on the last word's end. */
    fun stop() {
        stopped = true
    }

    /**
     * Records; [onLevel] gets the loudness (dB, about 0–90) every 20 ms and [onSpeech] fires when speech
     * starts. With [onPhrase], each phrase (speech up to a short pause, 1.5 s or more) goes there as a WAV
     * while recording goes on, for text as you speak; the result is then only the rest. [onGrowing] gets the
     * phrase being spoken again and again as it grows, every [every] frames of speech or a tenth of its length,
     * whichever is more (a long phrase is a lot to send). Returns a WAV file, or null when nothing (more) was said.
     */
    @SuppressLint("MissingPermission")
    suspend fun record(onLevel: (Float) -> Unit = {}, onSpeech: () -> Unit = {}, onPhrase: ((ByteArray) -> Unit)? = null, every: Int = 35, onGrowing: ((ByteArray) -> Unit)? = null): ByteArray? = withContext(Dispatchers.IO) {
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
        val finder = SpeechFinder()
        var tail = 12
        var speech = false
        var quiet = 0
        // Where the phrase being spoken starts in pcm, and whether it has speech yet.
        var phraseStart = 0
        var phraseFrame = 0
        var phraseSpeech = false
        var phrases = 0
        // The frame its first word was heard at, and the one it was last given to [onGrowing] at.
        var firstWord = 0
        var given = 0
        try {
            rec.startRecording()
            while (currentCoroutineContext().isActive && (!stopped || tail-- > 0)) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) continue
                bytes.clear()
                for (i in 0 until n) bytes.putShort(buf[i])
                pcm.write(bytes.array(), 0, n * 2)
                var sum = 0.0
                for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                val rms = sqrt(sum / n)
                onLevel((20 * log10(max(rms, 1.0))).toFloat())
                val loud = finder.add(rms, speaking = phraseSpeech)
                val frames = finder.frames
                if (loud && !phraseSpeech) {
                    phraseSpeech = true
                    firstWord = frames
                    given = frames
                }
                // Not once stopped: the phrase itself is about to go.
                if (onGrowing != null && loud && !stopped && frames - given >= max(every, (frames - firstWord) / 10)) {
                    given = frames
                    val all = pcm.toByteArray()
                    // from half a second before the first word: the quiet before it says nothing
                    onGrowing(wav(all.copyOfRange(max(phraseStart, all.size - (frames - firstWord + 25) * frame * 2), all.size), rate))
                }
                // A short pause after a phrase of 1.5 s or more: send it on.
                if (onPhrase != null && phraseSpeech && !loud && quiet == 24 && frames - phraseFrame >= 75) {
                    val all = pcm.toByteArray()
                    onPhrase(wav(all.copyOfRange(phraseStart, all.size), rate))
                    phraseStart = all.size
                    phraseFrame = frames
                    phraseSpeech = false
                    phrases++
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
        if (!phraseSpeech && !finder.saidSince(phraseFrame, unsure = stopped && phrases == 0)) return@withContext null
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

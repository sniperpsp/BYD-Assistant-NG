package com.bydassistantng.service

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.bydassistantng.util.AppLogger
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

private const val TAG = "WakeWord"
private const val SAMPLE_RATE = 16_000
private const val MODEL_ASSET = "model-pt"
private const val MODEL_VERSION = "vosk-model-small-pt-0.3"

/** At most this much of the sentence with the name is kept for the assistant (10 s of 16 kHz 16-bit audio). */
private const val MAX_SENTENCE_BYTES = SAMPLE_RATE * 2 * 10

/** How long after the name the rest of the sentence is waited for ("Claudinho, abre o YouTube"). */
private const val COMMAND_WAIT_MS = 4_000L

/**
 * Listens, offline, for the assistant's name ("Claudinho") and hands over what was said after it. Vosk's small Portuguese
 * model transcribes freely and the name is matched as a whole word: tested with three voices it caught the name and never
 * took "Cláudio" or "Cláudia" for it. A one-syllable name ("BID") was not usable: the model hears it as "de".
 *
 * The microphone is held only while nothing else needs it: [stop] releases it before a conversation, and the caller
 * does not start it during a phone call (see [micFree]). Only the name and the words after it leave this class; the
 * audio is never stored.
 */
class WakeWordListener(private val context: Context, private val onWake: (command: String, heard: List<ByteArray>) -> Unit) {
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    private var model: Model? = null

    val isListening: Boolean get() = running

    /** No phone call or VoIP call is using the audio. */
    fun micFree(): Boolean = context.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_NORMAL

    @SuppressLint("MissingPermission") // The service checks the microphone permission before starting it.
    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "wake-word").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val recognizerModel = runCatching { loadModel() }.getOrElse {
            AppLogger.logError(TAG, "Could not load the speech model", it)
            running = false
            return
        }
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_RECOGNITION, not VOICE_COMMUNICATION: held all the time, the call source put the unit's audio on its call
        // path and the speakers hissed.
        val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, SAMPLE_RATE))
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            AppLogger.log(TAG, "Microphone not available for the name")
            record.release()
            running = false
            return
        }
        val recognizer = Recognizer(recognizerModel, SAMPLE_RATE.toFloat())
        val buffer = ShortArray(SAMPLE_RATE / 10)
        var heardAt = 0L
        // The audio of the sentence being said (since the last one ended): with a request after the name it goes to the
        // assistant as speech, because this small model's transcript of it is often wrong ("abreu" for "abre o").
        val sentence = ArrayDeque<ByteArray>()
        var sentenceBytes = 0
        // Debug builds log, every 10 s, how loud the microphone was and what the model understood, to tune the name.
        var peak = 0
        var lastReport = System.currentTimeMillis()
        try {
            record.startRecording()
            AppLogger.log(TAG, "Listening for the name")
            while (running) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) continue
                ByteArray(n * 2).also { bytes ->
                    for (i in 0 until n) {
                        bytes[2 * i] = (buffer[i].toInt() and 0xFF).toByte()
                        bytes[2 * i + 1] = (buffer[i].toInt() shr 8).toByte()
                    }
                    sentence.addLast(bytes)
                    sentenceBytes += bytes.size
                    while (sentenceBytes > MAX_SENTENCE_BYTES) sentenceBytes -= sentence.removeFirst().size
                }
                if (com.bydassistantng.BuildConfig.DEBUG) {
                    for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buffer[i].toInt()))
                    if (System.currentTimeMillis() - lastReport > 10_000) {
                        AppLogger.log(TAG, "Mic peak in the last 10 s: $peak")
                        peak = 0
                        lastReport = System.currentTimeMillis()
                    }
                }
                val final = recognizer.acceptWaveForm(buffer, n)
                val text = JSONObject(if (final) recognizer.result else recognizer.partialResult)
                    .optString(if (final) "text" else "partial")
                if (final && text.isNotBlank() && com.bydassistantng.BuildConfig.DEBUG) AppLogger.log(TAG, "Understood: \"$text\"")
                if (heardAt == 0L && WakeWords.contains(text)) heardAt = System.currentTimeMillis()
                // The command is the end of the sentence the name started; it is taken when the sentence ends, or after a
                // few seconds of talking on.
                if (heardAt != 0L && (final || System.currentTimeMillis() - heardAt > COMMAND_WAIT_MS)) {
                    val said = if (final) text else JSONObject(recognizer.finalResult).optString("text")
                    val command = WakeWords.after(said)
                    AppLogger.log(TAG, "Heard the name" + if (command.isNotEmpty()) " with \"$command\"" else "")
                    running = false
                    onWake(command, sentence.toList())
                    break
                }
                if (final) {
                    sentence.clear()
                    sentenceBytes = 0
                }
            }
        } catch (e: Exception) {
            if (running) AppLogger.logError(TAG, "Listening for the name stopped", e)
        } finally {
            runCatching { record.stop() }
            record.release()
            recognizer.close()
            running = false
        }
    }

    /** The model ships in the APK's assets; it is copied out once (Vosk reads files) and kept for later starts. */
    private fun loadModel(): Model {
        model?.let { return it }
        val dir = File(context.filesDir, MODEL_VERSION)
        if (!File(dir, "done").exists()) {
            dir.deleteRecursively()
            copyAssets(MODEL_ASSET, dir)
            File(dir, "done").writeText("ok")
        }
        return Model(dir.absolutePath).also { model = it }
    }

    private fun copyAssets(path: String, target: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            context.assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
            return
        }
        target.mkdirs()
        children.forEach { copyAssets("$path/$it", File(target, it)) }
    }
}

/**
 * The names the assistant answers to. Each preset lists how Vosk's small Portuguese model writes it (tested with three
 * voices): "Claude" said in Portuguese comes out as "cláudia", so Claudinho answers to its variants. Names the model has
 * no word for (BYD, Jarvis, Íris, Luna) are left out of the presets: it never writes them. A name typed by the user is
 * matched as written.
 */
object WakeNames {
    const val DEFAULT = "Claudinho"
    val PRESETS: Map<String, Set<String>> = linkedMapOf(
        "Claudinho" to setOf("claudinho", "claudio", "claudia", "claude", "claudinha", "fraldinha"),
        "Bruno" to setOf("bruno"),
        "Carlos" to setOf("carlos"),
        "Pedro" to setOf("pedro"),
        "Lucas" to setOf("lucas"),
        "Sofia" to setOf("sofia"),
        "Helena" to setOf("helena"),
        "Max" to setOf("max"),
        "Bia" to setOf("bia"),
    )

    fun variants(name: String): Set<String> =
        PRESETS.entries.firstOrNull { it.key.equals(name.trim(), ignoreCase = true) }?.value
            ?: name.split(' ').map { WakeWords.plain(it) }.filter { it.isNotEmpty() }.toSet()
}

/** Finds the assistant's name in what the speech model wrote; accents are ignored ("cláudio" is "claudio"). */
object WakeWords {
    @Volatile var names: Set<String> = WakeNames.variants(WakeNames.DEFAULT)

    fun plain(word: String): String =
        java.text.Normalizer.normalize(word.lowercase().trim(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    fun contains(text: String): Boolean = text.split(' ').any { plain(it) in names }

    /** The words after the last time the name was said ("claudinho abre o youtube" -> "abre o youtube"). */
    fun after(text: String): String {
        val words = text.split(' ').filter { it.isNotBlank() }
        val index = words.indexOfLast { plain(it) in names }
        return if (index < 0) "" else words.drop(index + 1).joinToString(" ")
    }
}

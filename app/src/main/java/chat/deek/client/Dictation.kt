package chat.deek.client

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Writes what the user says into the message box, at the cursor. It never sends anything. */
class Dictation(private val context: Context, private val write: (TextFieldValue) -> Unit, private val complain: (String) -> Unit) {
    var listening by mutableStateOf(false); private set

    /** How loud the user is speaking, from 0 to 1. */
    var level by mutableFloatStateOf(0f); private set

    private var recognizer: SpeechRecognizer? = null
    private var before = ""
    private var after = ""
    private val written = mutableSetOf<String>()

    fun start(value: TextFieldValue) {
        cancel()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return complain("This phone has no speech recognition")
        before = value.text.take(value.selection.min)
        after = value.text.drop(value.selection.max)
        written.clear()
        written += value.text
        listening = true
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { it.setRecognitionListener(Listener(it)) }
        listen()
    }

    /** Stops listening but still accepts the words being worked out. */
    fun stop() {
        listening = false
        level = 0f
        recognizer?.stopListening()
    }

    /** Stops at once and leaves the box as it is. */
    fun cancel() {
        listening = false
        level = 0f
        recognizer.also { recognizer = null }?.destroy()
    }

    /** Something else changed the box, such as a reply or an emoji: let go, so its text isn't overwritten. */
    fun check(text: String) { if (recognizer != null && text !in written) cancel() }

    private fun listen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)

        recognizer?.startListening(intent)
    }

    /** Ignores late calls that belong to a recognizer we already let go of. */
    private inner class Listener(private val source: SpeechRecognizer) : RecognitionListener {
        private fun hear(results: Bundle?): String {
            val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            if (words.isNotEmpty()) write(splice(before, words, after).also { written += it.text })
            return words
        }

        override fun onPartialResults(results: Bundle?) { if (source === recognizer) hear(results) }

        override fun onResults(results: Bundle?) {
            if (source !== recognizer) return
            val words = hear(results)
            if (words.isNotEmpty()) before = splice(before, words, "").text

            // Recognizers finish after every pause; carry on until the user stops or goes quiet.
            if (listening) listen() else cancel()
        }

        override fun onError(error: Int) {
            if (source !== recognizer) return
            val asked = listening
            cancel()
            if (asked) problem(error)?.let(complain)
        }

        override fun onRmsChanged(rmsdB: Float) { if (source === recognizer && listening) level = ((rmsdB + 2) / 12).coerceIn(0f, 1f) }
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    companion object {
        /** Puts [words] between the two parts with sensible spaces, and the cursor right after them. */
        fun splice(before: String, words: String, after: String): TextFieldValue {
            val gap = if (before.isEmpty() || before.last().isWhitespace()) "" else " "
            val start = before + gap + words
            val end = if (after.isEmpty() || after.first().isWhitespace() || after.first() in ".,!?:;)") after else " $after"
            return TextFieldValue(start + end, TextRange(start.length))
        }

        /** Silence is a normal way to finish, so it has no message. */
        private fun problem(error: Int): String? = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "Dictation needs an internet connection"
            SpeechRecognizer.ERROR_AUDIO -> "The microphone isn't available"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Dictation needs permission to use the microphone"
            else -> "Dictation stopped (error $error)"
        }
    }
}

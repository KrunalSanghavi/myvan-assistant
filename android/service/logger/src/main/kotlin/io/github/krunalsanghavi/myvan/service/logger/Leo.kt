package io.github.krunalsanghavi.myvan.service.logger

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfig
import io.github.krunalsanghavi.myvan.core.domain.SessionState
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService

/**
 * The phone's microphone, turned into words on the phone itself (Vosk, offline): no audio or text leaves
 * the phone. The English model ships in the APK's assets (`model-en-us`) and is unpacked once on first use.
 * [onHeard] gets each finished stretch of speech, on the main thread.
 */
class LeoEar(context: Context, private val onHeard: (String) -> Unit, private val onProblem: (String) -> Unit) {
    private val app = context.applicationContext
    private var model: Model? = null
    private var service: SpeechService? = null
    private var stopped = false

    fun start() {
        stopped = false
        val m = model
        if (m != null) { listen(m); return }
        StorageService.unpack(
            app, "model-en-us", "model",
            object : StorageService.Callback<Model> {
                override fun onComplete(result: Model) { if (stopped) result.close() else { model = result; listen(result) } }
            },
            object : StorageService.Callback<IOException> {
                override fun onComplete(result: IOException) { onProblem("Leo's speech model isn't in this build of the app.") }
            },
        )
    }

    private fun listen(m: Model) {
        if (service != null) return
        try {
            val s = SpeechService(Recognizer(m, RATE), RATE)
            s.startListening(object : RecognitionListener {
                override fun onResult(hypothesis: String?) { text(hypothesis)?.let(onHeard) }
                override fun onFinalResult(hypothesis: String?) { text(hypothesis)?.let(onHeard) }
                override fun onPartialResult(hypothesis: String?) {}
                override fun onError(exception: Exception?) { onProblem("Leo can't use the microphone right now.") }
                override fun onTimeout() {}
            })
            service = s
        } catch (e: Exception) {   // no microphone permission, or another app holds the microphone
            onProblem("Leo can't use the microphone right now.")
        }
    }

    fun stop() {
        stopped = true
        service?.let { runCatching { it.stop(); it.shutdown() } }
        service = null
        model?.close()
        model = null
    }

    private companion object {
        const val RATE = 16_000f
        val TEXT = Regex("\"text\"\\s*:\\s*\"([^\"]*)\"")
        fun text(json: String?): String? = json?.let { TEXT.find(it)?.groupValues?.get(1) }?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * The hands-free assistant during a drive: hears its name (or an alias), answers from the live readings
 * ([Assistant]) with the phone's voice, and ignores everything else. It doesn't listen to itself: what it
 * hears while it is speaking is dropped. Questions that aren't about live readings go to [ask]: the Garage's
 * Ask (built-in answers, then the owner's AI provider).
 */
class Leo(
    context: Context,
    private val config: () -> DeviceConfig?,
    private val state: () -> SessionState,
    private val onProblem: (String) -> Unit = {},
    private val ask: suspend (String) -> Assistant.GarageAnswer? = { null },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var asking = 0
    private var hold: Runnable? = null
    private val voice = AlertVoice(context)
    private val ear = LeoEar(context, ::heard, onProblem)
    private val main = Handler(Looper.getMainLooper())
    private var awaitingUntil = 0L
    private var quietUntil = 0L
    var running = false
        private set

    fun start() { if (!running) { running = true; ear.start() } }

    fun stop() {
        running = false
        ear.stop()
        voice.shutdown()
        main.removeCallbacksAndMessages(null)
        scope.cancel()
    }

    private fun heard(text: String) {
        val now = System.currentTimeMillis()
        if (now < quietUntil) return
        val c = config() ?: return
        val names = Assistant.names(c.assistantName, c.assistantAliases)
        val w = Assistant.wake(text, names)
        val question = when {
            w != null -> w.question
            now < awaitingUntil -> text
            else -> return
        }
        awaitingUntil = 0
        asking++   // a new question replaces one still waiting for the Garage
        hold?.let(main::removeCallbacks)
        when (val r = Assistant.answer(question, state(), now, c.assistantName)) {
            Assistant.Reply.Listen -> { say("Yes?"); awaitingUntil = quietUntil + 8_000 }
            Assistant.Reply.Hush -> voice.hush()
            is Assistant.Reply.Say -> say(r.text)
            is Assistant.Reply.Ask -> deeper(r.question)
        }
    }

    // The Garage answers from saved data at once; an AI provider can take a few seconds, so say so.
    private fun deeper(question: String) {
        val token = asking
        val wait = Runnable { if (asking == token) say("One moment.") }
        hold = wait
        main.postDelayed(wait, 2_500)
        scope.launch {
            val a = withTimeoutOrNull(40_000) { ask(question) }
            main.removeCallbacks(wait)
            if (asking == token && running) say(Assistant.garageWords(a))
        }
    }

    // Roughly how long the voice takes, so the words it says aren't heard as a question.
    private fun say(text: String) {
        voice.hush()
        voice.say(text)
        quietUntil = System.currentTimeMillis() + 1_500 + text.split(' ').size * 420L
    }
}

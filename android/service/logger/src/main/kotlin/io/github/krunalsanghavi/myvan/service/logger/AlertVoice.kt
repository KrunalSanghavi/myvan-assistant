package io.github.krunalsanghavi.myvan.service.logger

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.krunalsanghavi.myvan.core.domain.Alert
import io.github.krunalsanghavi.myvan.core.domain.SpokenAlerts
import java.util.Locale

/**
 * Says alerts with the phone's own voice (section 5): `TextToSpeech`, no network. Music or navigation is
 * turned down while it speaks, then back up.
 */
class AlertVoice(context: Context, private val onReady: (AlertVoice) -> Unit = {}) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    private val pending = ArrayList<String>()
    private var ready = false
    private var n = 0
    var failed: String? = null
        private set

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            tts.setAudioAttributes(attrs)
            if (tts.isLanguageAvailable(Locale.US) >= TextToSpeech.LANG_AVAILABLE) tts.language = Locale.US
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (!tts.isSpeaking) audio.abandonAudioFocusRequest(focus) }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { audio.abandonAudioFocusRequest(focus) }
            })
            ready = true
            pending.forEach(::say)
            pending.clear()
        } else {
            failed = "This phone has no text-to-speech voice. Android Settings → search \"Text-to-speech\" → choose Speech Services by Google and install the English voice."
        }
        onReady(this)
    }

    fun say(text: String) {
        if (!ready) { pending += text; return }
        audio.requestAudioFocus(focus)
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "myvan-${n++}")
    }

    /** Stops anything being said or queued. */
    fun hush() {
        pending.clear()
        if (ready) tts.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }

    companion object {
        /** Settings' "Test the voice". Returns the voice so the caller can shut it down later. */
        fun test(context: Context): AlertVoice = AlertVoice(context).also { it.say("Warning. Coolant running hot. This is a test.") }
    }
}

/**
 * Turns each set of alerts into speech (per the owner's setting) and notifications that need no answer.
 * A notification goes away by itself when its alert clears.
 */
internal class AlertOutput(private val context: Context) {
    private val voice by lazy { AlertVoice(context) }
    private var voiceUsed = false
    private val spoken = SpokenAlerts()
    private val posted = SpokenAlerts()
    private val showing = HashSet<String>()
    private val nm = context.getSystemService(NotificationManager::class.java)

    init {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Van alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Problems found while driving, like the engine running hot."
            },
        )
    }

    fun update(alerts: List<Alert>, mode: SpokenAlerts.Mode, now: Long) {
        for (a in spoken.due(alerts, mode, now)) { voiceUsed = true; voice.say(SpokenAlerts.speech(a)) }
        val canPost = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        for (a in posted.due(alerts, SpokenAlerts.Mode.ALL, now)) if (canPost) {
            nm.notify(TAG, a.id.hashCode(), notification(a))
            showing += a.id
        }
        val ids = alerts.map { it.id }.toSet()
        showing.filter { it !in ids }.forEach { nm.cancel(TAG, it.hashCode()); showing -= it }
    }

    private fun notification(a: Alert): Notification {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recording)
            .setContentTitle(a.title)
            .setContentText(a.detail)
            .setStyle(Notification.BigTextStyle().bigText(a.detail))
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
            .setOnlyAlertOnce(!a.crit)
            .build()
    }

    fun close() {
        if (voiceUsed) voice.shutdown()
        showing.forEach { nm.cancel(TAG, it.hashCode()) }
        showing.clear()
    }

    private companion object {
        const val CHANNEL = "alerts"
        const val TAG = "alert"
    }
}

package io.github.krunalsanghavi.myvan

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import io.github.krunalsanghavi.myvan.core.sync.GarageData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * The Garage's Ask for the hands-free assistant, with no screen: the same bundled page in a WebView that is
 * never shown, with the phone's saved data, opened on the first question and closed after 3 minutes unused.
 * It never reaches the adapter (it is always told the app isn't connected), and it sends nothing anywhere
 * except, for questions the van's own data can't answer, the owner's AI provider with their own key, as Ask does.
 */
class GarageAsk(private val context: Context, private val data: GarageData) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var web: WebView? = null
    private var page = CompletableDeferred<JavaScriptReplyProxy>()
    private val pending = HashMap<Int, CompletableDeferred<Assistant.GarageAnswer>>()
    private var n = 0
    private val close = Runnable { shut() }

    suspend fun ask(question: String): Assistant.GarageAnswer? = withContext(Dispatchers.Main) {
        main.removeCallbacks(close)
        if (web == null && !open()) return@withContext null
        val p = withTimeoutOrNull(20_000) { page.await() } ?: run { shut(); return@withContext null }
        val id = ++n
        val d = CompletableDeferred<Assistant.GarageAnswer>()
        pending[id] = d
        p.postMessage(buildJsonObject { put("t", "ask"); put("id", id); put("q", question) }.toString())
        val a = withTimeoutOrNull(35_000) { d.await() }
        pending.remove(id)
        main.postDelayed(close, 3 * 60_000L)
        a
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        val assets = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()
        page = CompletableDeferred()
        val w = WebView(context.applicationContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    assets.shouldInterceptRequest(request.url)
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !request.url.toString().startsWith("$ORIGIN/")   // nothing to show: other pages never open
            }
        }
        WebViewCompat.addWebMessageListener(w, "myvanNative", setOf(ORIGIN)) { _, message: WebMessageCompat, origin: Uri, isMainFrame, reply ->
            if (!isMainFrame || origin.toString().trimEnd('/') != ORIGIN) return@addWebMessageListener
            val m = runCatching { Json.parseToJsonElement(message.data ?: "") as? JsonObject }.getOrNull() ?: return@addWebMessageListener
            fun str(k: String) = (m[k] as? JsonPrimitive)?.contentOrNull
            when (str("t")) {
                "hello" -> scope.launch {
                    val d = data.snapshot()
                    reply.postMessage(buildJsonObject { put("t", "data"); put("d", JsonObject(d.mapValues { JsonPrimitive(it.value) })) }.toString())
                    reply.postMessage(buildJsonObject { put("t", "state"); put("connected", false) }.toString())
                    page.complete(reply)
                }
                "answer" -> {
                    val id = (m["id"] as? JsonPrimitive)?.intOrNull ?: return@addWebMessageListener
                    pending[id]?.complete(Assistant.GarageAnswer(str("text").orEmpty(), str("from").orEmpty()))
                }
                "set" -> {
                    val k = str("k") ?: return@addWebMessageListener
                    val v = (m["v"] as? JsonPrimitive)?.contentOrNull
                    scope.launch { data.set(k, v) }
                }
            }
        }
        w.loadUrl(START)
        web = w
        return true
    }

    private fun shut() {
        main.removeCallbacks(close)
        pending.values.forEach { it.complete(Assistant.GarageAnswer("", "error")) }
        pending.clear()
        web?.destroy()
        web = null
        page = CompletableDeferred()
    }

    private companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val START = "$ORIGIN/assets/garage/index.html"
    }
}

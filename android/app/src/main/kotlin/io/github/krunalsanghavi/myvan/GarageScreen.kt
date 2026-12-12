package io.github.krunalsanghavi.myvan

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.print.PrintManager
import android.speech.RecognizerIntent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.krunalsanghavi.myvan.core.sync.GarageData
import io.github.krunalsanghavi.myvan.service.logger.AlertVoice
import io.github.krunalsanghavi.myvan.service.logger.GarageBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val START = "$ORIGIN/assets/garage/index.html"

/** The Garage's own tabs: the page's screen id and the tab's name. */
private val SECTIONS = listOf("health" to "Health", "codes" to "Codes", "more" to "Tools")

/** What the page says it is showing: its screen, the tab that screen belongs to, its title, and whether back has somewhere to go. */
private data class PageView(val v: String = "health", val tab: String = "health", val title: String = "Health", val back: Boolean = false)

/**
 * The Garage (section 5): the web app, bundled in the APK, for the parked-only screens (health report,
 * codes, self-tests, maintenance, recalls, Ask, the finder). The page hides its own header and tab bar here;
 * this screen gives it the app's tabs, title and back button instead, so there is one set of bars.
 * It loads only bundled content, with file and content access off. Its one channel to the app (`myvanNative`)
 * is open only to the app's own origin, and every adapter request on it goes through [GarageBridge]'s allowlist.
 * Links to other sites open in the browser. A WebView can't use the microphone or speak, so the page's mic opens
 * the phone's own speech-to-text window (the app itself needs no microphone permission), and spoken answers use
 * the phone's own voice, as alerts do.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GarageScreen(data: GarageData, onHome: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val page = remember { arrayOfNulls<JavaScriptReplyProxy>(1) }
    val web = remember { arrayOfNulls<WebView>(1) }
    val buffer = remember { StringBuilder() }
    var view by remember { mutableStateOf(PageView()) }
    val voice = remember { arrayOfNulls<AlertVoice>(1) }

    fun post(m: JsonObject) = page[0]?.postMessage(m.toString())
    fun state(connected: Boolean) = buildJsonObject { put("t", "state"); put("connected", connected) }

    LaunchedEffect(Unit) { GarageBridge.connected.collect { post(state(it)) } }
    DisposableEffect(Unit) { onDispose { GarageBridge.release(); voice[0]?.shutdown(); scope.cancel() } }
    fun heard(text: String?, error: String? = null) = post(buildJsonObject {
        put("t", "heard")
        if (text != null) put("text", text) else put("error", error ?: "no-speech")
    })
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (r.resultCode == Activity.RESULT_OK && !text.isNullOrEmpty()) heard(text) else heard(null, "no-speech")
    }
    // The phone's back button steps back inside the Garage first (a panel, then a screen), then leaves it.
    BackHandler(enabled = view.back) { post(buildJsonObject { put("t", "back") }) }

    Column(modifier) {
        if (view.back) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { post(buildJsonObject { put("t", "back") }) }) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
                }
                Text(
                    view.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
        } else {
            val selected = SECTIONS.indexOfFirst { it.first == view.tab }.coerceAtLeast(0)
            TabRow(selectedTabIndex = selected) {
                SECTIONS.forEachIndexed { i, (v, name) ->
                    Tab(
                        selected = i == selected,
                        onClick = { view = view.copy(v = v, tab = v); post(buildJsonObject { put("t", "show"); put("v", v) }) },
                        text = { Text(name) },
                    )
                }
            }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx ->
                val assets = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx)).build()
                WebView(ctx).apply {
                    web[0] = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : WebViewClientCompat() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                            assets.shouldInterceptRequest(request.url)

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (request.url.toString().startsWith("$ORIGIN/")) return false
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            return true
                        }
                    }
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                        WebViewCompat.addWebMessageListener(this, "myvanNative", setOf(ORIGIN)) { _, message: WebMessageCompat, origin: Uri, isMainFrame, reply ->
                            if (!isMainFrame || origin.toString().trimEnd('/') != ORIGIN) return@addWebMessageListener
                            val m = runCatching { Json.parseToJsonElement(message.data ?: "") as? JsonObject }.getOrNull() ?: return@addWebMessageListener
                            fun str(k: String) = (m[k] as? JsonPrimitive)?.contentOrNull
                            when (str("t")) {
                                "hello" -> {
                                    page[0] = reply
                                    buffer.clear()
                                    scope.launch {
                                        val d = data.snapshot()
                                        post(buildJsonObject { put("t", "data"); put("d", JsonObject(d.mapValues { JsonPrimitive(it.value) })) })
                                        post(state(GarageBridge.connected.value))
                                    }
                                }
                                "view" -> view = PageView(
                                    v = str("v") ?: "health",
                                    tab = str("tab") ?: "health",
                                    title = str("title") ?: "Garage",
                                    back = (m["back"] as? JsonPrimitive)?.booleanOrNull == true,
                                )
                                "home" -> onHome()
                                "listen" -> {
                                    voice[0]?.hush()
                                    val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                                        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask about your van")
                                    try { listen.launch(ask) } catch (_: ActivityNotFoundException) { heard(null, "unavailable") }
                                }
                                "say" -> str("s")?.takeIf { it.isNotBlank() }?.let { words ->
                                    val v = voice[0] ?: AlertVoice(context).also { voice[0] = it }
                                    v.hush()
                                    v.say(words)
                                }
                                "hush" -> voice[0]?.hush()
                                "print" -> web[0]?.let { w ->
                                    val pm = context.getSystemService(PrintManager::class.java)
                                    runCatching { pm?.print("MyVan health report", w.createPrintDocumentAdapter("MyVan health report"), null) }
                                }
                                "share" -> {
                                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_SUBJECT, str("title") ?: "MyVan health report")
                                        .putExtra(Intent.EXTRA_TEXT, str("text").orEmpty())
                                    runCatching { context.startActivity(Intent.createChooser(send, "Share the health report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                }
                                "tx" -> {
                                    buffer.append(m["s"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                    while (true) {
                                        val i = buffer.indexOf("\r")
                                        if (i < 0) break
                                        val line = buffer.substring(0, i)
                                        buffer.delete(0, i + 1)
                                        scope.launch {
                                            val r = GarageBridge.send(line)
                                            if (r == null) post(state(false))
                                            else post(buildJsonObject { put("t", "rx"); put("s", "$r\r\r>") })
                                        }
                                    }
                                }
                                "release" -> GarageBridge.release()
                                "set" -> {
                                    val k = str("k") ?: return@addWebMessageListener
                                    val v = (m["v"] as? JsonPrimitive)?.contentOrNull
                                    scope.launch { data.set(k, v) }
                                }
                            }
                        }
                    }
                    loadUrl(START)
                }
            },
            onRelease = { web[0] = null; it.destroy() },
        )
    }
}

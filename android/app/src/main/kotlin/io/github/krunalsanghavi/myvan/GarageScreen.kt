package io.github.krunalsanghavi.myvan

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.krunalsanghavi.myvan.core.sync.GarageData
import io.github.krunalsanghavi.myvan.service.logger.GarageBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val START = "$ORIGIN/assets/garage/index.html"

/**
 * The Garage (section 5): the web app, bundled in the APK, for the parked-only screens (health report,
 * codes, self-tests, maintenance, recalls, Ask, the finder). It loads only bundled content, with file and
 * content access off. Its one channel to the app (`myvanNative`) is open only to the app's own origin,
 * and every adapter request on it goes through [GarageBridge]'s allowlist. Links to other sites open in the browser.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GarageScreen(data: GarageData, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val page = remember { arrayOfNulls<JavaScriptReplyProxy>(1) }
    val buffer = remember { StringBuilder() }

    fun post(m: JsonObject) = page[0]?.postMessage(m.toString())
    fun state(connected: Boolean) = buildJsonObject { put("t", "state"); put("connected", connected) }

    LaunchedEffect(Unit) { GarageBridge.connected.collect { post(state(it)) } }
    DisposableEffect(Unit) { onDispose { GarageBridge.release(); scope.cancel() } }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val assets = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx)).build()
            WebView(ctx).apply {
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
                        when (m["t"]?.jsonPrimitive?.contentOrNull) {
                            "hello" -> {
                                page[0] = reply
                                buffer.clear()
                                scope.launch {
                                    val d = data.snapshot()
                                    post(buildJsonObject { put("t", "data"); put("d", JsonObject(d.mapValues { JsonPrimitive(it.value) })) })
                                    post(state(GarageBridge.connected.value))
                                }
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
                                val k = m["k"]?.jsonPrimitive?.contentOrNull ?: return@addWebMessageListener
                                val v = (m["v"] as? JsonPrimitive)?.contentOrNull
                                scope.launch { data.set(k, v) }
                            }
                        }
                    }
                }
                loadUrl(START)
            }
        },
        onRelease = { it.destroy() },
    )
}

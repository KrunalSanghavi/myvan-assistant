package io.github.krunalsanghavi.myvan.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The only hosts the app may call (CLAUDE.md, "Approved network calls"; section B, NETWORK). Google's own
 * sign-in runs inside Play services. Every request this module makes is checked against this list.
 */
object ApprovedHosts {
    val HOSTS = setOf("www.googleapis.com", "oauth2.googleapis.com")

    fun check(url: URL): URL {
        require(url.protocol == "https" && url.host in HOSTS) { "Blocked: ${url.host} is not an approved host" }
        return url
    }
}

/** Google Drive's hidden app folder (scope `drive.appdata`): only this app can see the file. Port of `gdrive`. */
class DriveAppData(private val token: suspend () -> String) : Cloud {
    private val api = "https://www.googleapis.com/drive/v3"
    private val upload = "https://www.googleapis.com/upload/drive/v3"

    suspend fun who(): String {
        val j = Json.parseToJsonElement(call("GET", "$api/about?fields=user(emailAddress)")).jsonObject
        return (j["user"] as? JsonObject)?.get("emailAddress")?.jsonPrimitive?.content.orEmpty()
    }

    override suspend fun read(): Cloud.File {
        val q = URLEncoder.encode("name='${SyncFormat.FILE}'", "UTF-8")
        val j = Json.parseToJsonElement(call("GET", "$api/files?spaces=appDataFolder&q=$q&fields=files(id,headRevisionId)&orderBy=modifiedTime%20desc")).jsonObject
        val f = (j["files"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return Cloud.File(null, null, null)
        val id = f.getValue("id").jsonPrimitive.content
        return Cloud.File(id, f["headRevisionId"]?.jsonPrimitive?.content, call("GET", "$api/files/${enc(id)}?alt=media"))
    }

    override suspend fun revision(id: String): String? =
        Json.parseToJsonElement(call("GET", "$api/files/${enc(id)}?fields=headRevisionId")).jsonObject["headRevisionId"]?.jsonPrimitive?.content

    override suspend fun write(id: String?, text: String) {
        if (id != null) {
            call("PATCH", "$upload/files/${enc(id)}?uploadType=media", text, "application/json")
            return
        }
        val bd = "myvan" + System.currentTimeMillis().toString(36)
        val meta = """{"name":"${SyncFormat.FILE}","parents":["appDataFolder"]}"""
        val body = "--$bd\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$bd\r\nContent-Type: application/json\r\n\r\n$text\r\n--$bd--"
        call("POST", "$upload/files?uploadType=multipart", body, "multipart/related; boundary=$bd")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private suspend fun call(method: String, url: String, body: String? = null, type: String? = null): String {
        val t = token()
        return withContext(Dispatchers.IO) { http(method, url, body, type, t) }
    }

    companion object {
        /** Signing out: tells Google to forget the token (`oauth2.googleapis.com/revoke`). */
        suspend fun revoke(token: String) = withContext(Dispatchers.IO) {
            runCatching { http("POST", "https://oauth2.googleapis.com/revoke", "token=" + URLEncoder.encode(token, "UTF-8"), "application/x-www-form-urlencoded", null) }
        }

        internal fun http(method: String, url: String, body: String?, type: String?, token: String?): String {
            val c = ApprovedHosts.check(URL(url)).openConnection() as HttpURLConnection
            try {
                // HttpURLConnection has no PATCH; Google accepts the override header.
                c.requestMethod = if (method == "PATCH") "POST" else method
                if (method == "PATCH") c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    c.doOutput = true
                    type?.let { c.setRequestProperty("Content-Type", it) }
                    c.outputStream.use { it.write(body.encodeToByteArray()) }
                }
                val code = c.responseCode
                if (code == 401) throw SyncError("Google sign-in needs renewing. Sign in again in Settings.", auth = true)
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
                if (code == 403 && "quota" in text.lowercase()) {
                    throw SyncError("Your Google Drive is full, so the copy couldn't be saved. Free up space in Google Drive, then sync again.")
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                return text
            } finally {
                c.disconnect()
            }
        }
    }
}

package io.github.krunalsanghavi.myvan.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A sync problem, with words for the owner. [locked]: a passphrase is needed. [reset]: offer to replace the cloud copy. */
class SyncError(val friendly: String, val locked: Boolean = false, val reset: Boolean = false, val auth: Boolean = false) : Exception(friendly)

/** One copy of the synced data: the web app's `{ data, mtimes, tomb }`. */
data class SyncCopy(
    val data: Map<String, JsonElement>,
    val mtimes: Map<String, Long> = emptyMap(),
    val tomb: Map<String, Long> = emptyMap(),
    val sealed: Boolean = false,
) {
    companion object {
        val EMPTY = SyncCopy(emptyMap())
    }
}

/**
 * Port of the web app's cloud sync format (index.html: `syncable`, `mergeSync`, `canon`, `sealSync`,
 * `openSync`). Golden fixtures (`sync.json`) check the merge and that files sealed by the JS open here.
 * Run `npm run fixtures` after changing any of them.
 */
object SyncFormat {
    const val FORMAT = 1
    const val FILE = "myvan-sync.json"
    val SYNCABLE = Regex("""^(profiles|fuelPrice|recallClosed|note:.+|chk:.+|(car\.[a-z0-9]+\.)?(drives|services|maint|vin|recalls|selftests))$""")
    private val CAR_PREFIX = Regex("""^car\.[^.]+\.""")
    private const val ITERATIONS = 200_000

    fun syncable(k: String) = SYNCABLE.matches(k)

    /** `mergeSync`: drives and service records are combined; for everything else the newer change wins. */
    fun merge(l: SyncCopy, r: SyncCopy): SyncCopy {
        val tomb = LinkedHashMap<String, Long>()
        for (t in listOf(l.tomb, r.tomb)) for ((id, at) in t) tomb[id] = maxOf(at, tomb[id] ?: 0)
        val data = LinkedHashMap<String, JsonElement>()
        val mtimes = LinkedHashMap<String, Long>()
        for (k in LinkedHashSet(l.data.keys + r.data.keys)) {
            if (!syncable(k)) continue
            val lt = l.mtimes[k] ?: 0
            val rt = r.mtimes[k] ?: 0
            val useL = k !in r.data || (k in l.data && lt >= rt)
            val win = if (useL) l.data[k] else r.data[k]
            val lose = if (useL) r.data[k] else l.data[k]
            if (maxOf(lt, rt) != 0L) mtimes[k] = maxOf(lt, rt)
            data[k] = when (k.replace(CAR_PREFIX, "")) {
                "drives" -> JsonArray(unionBy(win, lose, "t").sortedBy { num(it.jsonObject["t"]) }.takeLast(400))
                "services" -> JsonArray(unionBy(win, lose, "id").filter { (tomb[tombKey(it.jsonObject["id"])] ?: 0L) == 0L })
                else -> win ?: JsonNull
            }
        }
        return SyncCopy(data, mtimes, tomb)
    }

    private fun unionBy(win: JsonElement?, lose: JsonElement?, field: String): List<JsonElement> {
        val m = LinkedHashMap<String, JsonElement>()
        for (src in listOf(lose, win)) {
            if (src !is JsonArray) continue
            for (x in src) {
                if (x !is JsonObject) continue
                val id = x[field]?.takeIf { it !is JsonNull } ?: continue
                m[key(id)] = x
            }
        }
        return m.values.toList()
    }

    private fun key(e: JsonElement?): String = when (e) {
        is JsonPrimitive -> (if (e.isString) "s:" else "n:") + (if (e.isString) e.content else jsNumber(e.content))
        null -> ""
        else -> e.toString()
    }

    /** `tomb[s.id]` in JS: the id as a property name. */
    private fun tombKey(e: JsonElement?): String = when (e) {
        is JsonPrimitive -> if (e.isString) e.content else jsNumber(e.content)
        else -> e.toString()
    }

    private fun num(e: JsonElement?): Double = (e as? JsonPrimitive)?.doubleOrNull ?: Double.NaN

    /** JSON with object keys sorted and numbers written as JavaScript writes them, for comparing copies. */
    fun canon(e: JsonElement?): String = when (e) {
        null, is JsonNull -> "null"
        is JsonObject -> e.keys.sorted().joinToString(",", "{", "}") { JsonPrimitive(it).toString() + ":" + canon(e[it]) }
        is JsonArray -> e.joinToString(",", "[", "]") { canon(it) }
        is JsonPrimitive -> if (e.isString || e.content == "true" || e.content == "false") e.toString() else jsNumber(e.content)
    }

    fun canon(c: SyncCopy): String = canon(body(c))

    /** A number as `JSON.stringify` writes it: 1 not 1.0, 0.0001 not 1.0E-4. */
    fun jsNumber(text: String): String {
        if (text.none { it == '.' || it == 'e' || it == 'E' }) return text
        val d = text.toDoubleOrNull() ?: return text
        if (d == Math.rint(d) && Math.abs(d) < 1e21) return BigDecimal(d).toBigInteger().toString()
        return BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
    }

    /** Numbers rewritten as JavaScript writes them, so both apps produce the same file. */
    fun normalize(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { normalize(it.value) })
        is JsonArray -> JsonArray(e.map(::normalize))
        is JsonPrimitive -> if (e.isString || e is JsonNull || e.content == "true" || e.content == "false") e else JsonPrimitive(BigDecimal(jsNumber(e.content)))
    }

    private fun body(c: SyncCopy) = buildJsonObject {
        put("data", JsonObject(c.data))
        put("mtimes", JsonObject(c.mtimes.mapValues { JsonPrimitive(it.value) }))
        put("tomb", JsonObject(c.tomb.mapValues { JsonPrimitive(it.value) }))
    }

    /** `sealSync`: the file to save. With a passphrase the body is AES-GCM encrypted, so Google stores only scrambled data. */
    fun seal(c: SyncCopy, pass: String?, appVersion: String, updated: String, random: SecureRandom = SecureRandom()): String {
        val body = normalize(body(c)).jsonObject
        val head = buildJsonObject {
            put("app", "myvan-assistant"); put("kind", "sync"); put("format", FORMAT); put("appVersion", appVersion); put("updated", updated)
        }
        if (pass.isNullOrEmpty()) return JsonObject(head + body).toString()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, passKey(pass, salt), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(body.toString().encodeToByteArray())
        val b64 = Base64.getEncoder()
        val enc = buildJsonObject { put("salt", b64.encodeToString(salt)); put("iv", b64.encodeToString(iv)); put("ct", b64.encodeToString(ct)) }
        return JsonObject(head + ("enc" to enc)).toString()
    }

    /** `openSync`: reads a file from Google Drive, with the same messages as the web app. */
    fun open(text: String, pass: String?): SyncCopy {
        val f = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (f == null || f["app"]?.jsonPrimitive?.content != "myvan-assistant" || f["kind"]?.jsonPrimitive?.content != "sync") {
            throw SyncError("The copy in Google Drive is damaged, so it wasn't used.", reset = true)
        }
        if ((f["format"]?.jsonPrimitive?.doubleOrNull ?: 0.0) > FORMAT) {
            throw SyncError("The copy in Google Drive was made by a newer version of MyVan. Update the app on this device, then sync again.")
        }
        var body: JsonObject = f
        val enc = f["enc"] as? JsonObject
        if (enc != null) {
            if (pass.isNullOrEmpty()) throw SyncError("The copy in Google Drive is locked with a passphrase. Enter it in Settings to sync.", locked = true)
            body = try {
                val b64 = Base64.getDecoder()
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, passKey(pass, b64.decode(enc.str("salt"))), GCMParameterSpec(128, b64.decode(enc.str("iv"))))
                Json.parseToJsonElement(cipher.doFinal(b64.decode(enc.str("ct"))).decodeToString()) as JsonObject
            } catch (e: Exception) {
                throw SyncError("That passphrase doesn't unlock the copy in Google Drive. Check it and try again.", locked = true, reset = true)
            }
        }
        val data = body["data"] as? JsonObject ?: throw SyncError("The copy in Google Drive is damaged, so it wasn't used.", reset = true)
        return SyncCopy(data, times(body["mtimes"]), times(body["tomb"]), sealed = enc != null)
    }

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    private fun times(e: JsonElement?): Map<String, Long> =
        (e as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { k to it.toLong() } }?.toMap() ?: emptyMap()

    private fun passKey(pass: String, salt: ByteArray): SecretKeySpec {
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pass.toCharArray(), salt, ITERATIONS, 256)).encoded
        return SecretKeySpec(raw, "AES")
    }
}

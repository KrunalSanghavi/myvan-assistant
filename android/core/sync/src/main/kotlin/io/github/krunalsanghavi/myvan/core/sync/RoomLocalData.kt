package io.github.krunalsanghavi.myvan.core.sync

import androidx.room.withTransaction
import io.github.krunalsanghavi.myvan.core.data.DriveEntity
import io.github.krunalsanghavi.myvan.core.data.KvEntity
import io.github.krunalsanghavi.myvan.core.data.MTIMES_KEY
import io.github.krunalsanghavi.myvan.core.data.MyVanDatabase
import io.github.krunalsanghavi.myvan.core.data.TOMB_KEY
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * This phone's side of sync. The van's drives ("drives") live in the drive table, each kept as the JSON it
 * arrived as, so fields only the web app knows survive. Every other synced key (service records, other cars,
 * notes) is kept verbatim in the kv table, so a laptop's data passes through this phone unchanged.
 */
class RoomLocalData(private val db: MyVanDatabase) : LocalData {
    override suspend fun snapshot(): SyncCopy {
        val data = LinkedHashMap<String, JsonElement>()
        val kv = db.kv().all().associate { it.key to it.json }
        for ((k, v) in kv) if (SyncFormat.syncable(k)) parse(v)?.let { data[k] = it }
        val drives = db.drives().allOnce().mapNotNull { parse(it.json) }
        if (drives.isNotEmpty()) data["drives"] = JsonArray(drives.takeLast(400))
        return SyncCopy(data, times(kv[MTIMES_KEY]), times(kv[TOMB_KEY]))
    }

    override suspend fun apply(merged: SyncCopy, before: SyncCopy): Int = db.withTransaction {
        var added = 0
        val rows = ArrayList<KvEntity>()
        for ((k, v) in merged.data) {
            if (SyncFormat.canon(v) == SyncFormat.canon(before.data[k])) continue
            if (k == "drives") {
                val have = before.data["drives"].tArray()
                // Drives are only added: older ones past the 400 kept in the file stay on this phone.
                val new = (v as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { d ->
                    val t = (d["t"] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: return@mapNotNull null
                    if (t !in have) added++
                    DriveEntity(t, d.toString())
                }
                db.drives().putAll(new)
            } else {
                rows += KvEntity(k, SyncFormat.normalize(v).toString())
            }
        }
        rows += KvEntity(MTIMES_KEY, JsonObject(merged.mtimes.mapValues { JsonPrimitive(it.value) }).toString())
        rows += KvEntity(TOMB_KEY, JsonObject(merged.tomb.mapValues { JsonPrimitive(it.value) }).toString())
        db.kv().putAll(rows)
        added
    }

    private fun JsonElement?.tArray(): Set<Long> =
        (this as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("t") as? JsonPrimitive)?.doubleOrNull?.toLong() }.toSet()

    private fun parse(s: String) = runCatching { Json.parseToJsonElement(s) }.getOrNull()

    private fun times(s: String?): Map<String, Long> =
        s?.let { parse(it) as? JsonObject }?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { k to it.toLong() } }?.toMap() ?: emptyMap()
}

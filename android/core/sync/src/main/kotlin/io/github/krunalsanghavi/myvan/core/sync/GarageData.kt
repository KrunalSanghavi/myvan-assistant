package io.github.krunalsanghavi.myvan.core.sync

import io.github.krunalsanghavi.myvan.core.data.DriveEntity
import io.github.krunalsanghavi.myvan.core.data.KvEntity
import io.github.krunalsanghavi.myvan.core.data.MyVanDatabase
import io.github.krunalsanghavi.myvan.core.data.touchMtime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * The phone's saved data, shared with the Garage page (section 5): the page gets the same keys sync uses,
 * and each change it makes comes back here, is saved and synced. Only syncable keys pass either way.
 */
class GarageData(private val db: MyVanDatabase) {
    /** Key → JSON text, as the page's localStorage holds it. */
    suspend fun snapshot(): Map<String, String> = RoomLocalData(db).snapshot().data.mapValues { it.value.toString() }

    suspend fun set(key: String, json: String?) {
        if (!SyncFormat.syncable(key)) return
        if (key == "drives") {
            // Drives are only added: the page holds the latest 400, the phone keeps them all.
            val arr = json?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() } ?: return
            db.drives().putAll(arr.filterIsInstance<JsonObject>().mapNotNull { d ->
                (d["t"] as? JsonPrimitive)?.doubleOrNull?.toLong()?.let { DriveEntity(it, d.toString()) }
            })
        } else if (json == null) {
            db.kv().remove(key)
        } else {
            if (runCatching { Json.parseToJsonElement(json) }.isFailure) return
            db.kv().putAll(listOf(KvEntity(key, json)))
        }
        touchMtime(db, key, System.currentTimeMillis())
        SyncController.soon()
    }
}

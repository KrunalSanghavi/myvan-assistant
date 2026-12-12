package io.github.krunalsanghavi.myvan.core.data

import android.content.Context
import android.content.SharedPreferences
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import io.github.krunalsanghavi.myvan.core.domain.BtDevice
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfig
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfigStore
import io.github.krunalsanghavi.myvan.core.domain.ActiveDrive
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true; explicitNulls = true }

/** [onAdded] runs after each new drive, so it can be synced soon. */
class RoomDriveRepository(private val db: MyVanDatabase, private val onAdded: () -> Unit = {}) : DriveRepository {
    override val drives: Flow<List<DriveSummary>> = db.drives().all().map { rows ->
        rows.mapNotNull { runCatching { json.decodeFromString(DriveSummary.serializer(), it.json) }.getOrNull() }
    }

    override suspend fun add(drive: DriveSummary) {
        db.drives().put(DriveEntity(drive.t, json.encodeToString(DriveSummary.serializer(), drive)))
        touchMtime(db, "drives", System.currentTimeMillis())
        onAdded()
    }
}

class RoomCheckpointStore(private val db: MyVanDatabase) : CheckpointStore {
    override suspend fun load(): ActiveDrive? =
        db.checkpoint().get()?.let { runCatching { json.decodeFromString(ActiveDrive.serializer(), it.json) }.getOrNull() }

    override suspend fun save(drive: ActiveDrive) {
        db.checkpoint().put(CheckpointEntity(json = json.encodeToString(ActiveDrive.serializer(), drive), at = drive.lastSeen))
    }

    override suspend fun clear() = db.checkpoint().clear()
}

/** Notes when a synced key last changed on this phone (`syncTouch` in the web app). */
suspend fun touchMtime(db: MyVanDatabase, key: String, at: Long) {
    val row = db.kv().get(MTIMES_KEY)
    val m = row?.let { runCatching { json.parseToJsonElement(it.json) as? kotlinx.serialization.json.JsonObject }.getOrNull() }.orEmpty().toMutableMap()
    m[key] = kotlinx.serialization.json.JsonPrimitive(at)
    db.kv().putAll(listOf(KvEntity(MTIMES_KEY, kotlinx.serialization.json.JsonObject(m).toString())))
}

/** Sync bookkeeping keys: never synced themselves, like `odxsync:` in the web app. */
const val MTIMES_KEY = "odxsync:mtimes"
const val TOMB_KEY = "odxsync:tomb"

/** Settings that belong to this phone only (never in backups or sync), like the `odxdev:` keys in the web app. */
class DeviceSettings(context: Context) : DeviceConfigStore {
    private val prefs = context.applicationContext.getSharedPreferences("myvan-device", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(read())

    override val config: StateFlow<DeviceConfig> = _config.asStateFlow()

    @Synchronized
    override fun update(change: (DeviceConfig) -> DeviceConfig) {
        val c = change(_config.value)
        prefs.edit().apply {
            putDevice("adapter", c.adapter)
            putDevice("headUnit", c.headUnit)
            putBoolean("autoStart", c.autoStart)
            putBoolean("startOnCharge", c.startOnCharge)
            putBoolean("sleepAdapter", c.sleepAdapter)
            putString("speak", c.speak)
            putBoolean("assistant", c.assistant)
            putString("assistantName", c.assistantName)
            putString("assistantAliases", c.assistantAliases.joinToString("\n"))
        }.apply()
        _config.value = c
    }

    private fun SharedPreferences.Editor.putDevice(key: String, d: BtDevice?) {
        if (d == null) { remove(key + "Address"); remove(key + "Name") }
        else { putString(key + "Address", d.address); putString(key + "Name", d.name) }
    }

    private fun device(key: String, fallback: String): BtDevice? =
        prefs.getString(key + "Address", null)?.let { BtDevice(it, prefs.getString(key + "Name", null) ?: fallback) }

    private fun read() = DeviceConfig(
        adapter = device("adapter", "OBD adapter"),
        autoStart = prefs.getBoolean("autoStart", false),
        headUnit = device("headUnit", "Van"),
        startOnCharge = prefs.getBoolean("startOnCharge", false),
        sleepAdapter = prefs.getBoolean("sleepAdapter", false),
        speak = prefs.getString("speak", "off") ?: "off",
        assistant = prefs.getBoolean("assistant", false),
        assistantName = prefs.getString("assistantName", null)?.takeIf { it.isNotBlank() } ?: Assistant.DEFAULT_NAME,
        assistantAliases = prefs.getString("assistantAliases", null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty(),
    )
}

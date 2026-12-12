package io.github.krunalsanghavi.myvan.core.data

import android.content.Context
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

class RoomDriveRepository(private val db: MyVanDatabase) : DriveRepository {
    override val drives: Flow<List<DriveSummary>> = db.drives().all().map { rows ->
        rows.mapNotNull { runCatching { json.decodeFromString(DriveSummary.serializer(), it.json) }.getOrNull() }
    }

    override suspend fun add(drive: DriveSummary) {
        db.drives().put(DriveEntity(drive.t, json.encodeToString(DriveSummary.serializer(), drive)))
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

/** Settings that belong to this phone only (never in backups or sync), like the `odxdev:` keys in the web app. */
class DeviceSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("myvan-device", Context.MODE_PRIVATE)
    private val _adapter = MutableStateFlow(read())

    /** The adapter picked in Setup, or null. */
    val adapter: StateFlow<PairedAdapter?> = _adapter.asStateFlow()

    fun setAdapter(a: PairedAdapter?) {
        prefs.edit().apply {
            if (a == null) { remove("adapterAddress"); remove("adapterName") }
            else { putString("adapterAddress", a.address); putString("adapterName", a.name) }
        }.apply()
        _adapter.value = a
    }

    private fun read(): PairedAdapter? =
        prefs.getString("adapterAddress", null)?.let { PairedAdapter(it, prefs.getString("adapterName", null) ?: "OBD adapter") }
}

data class PairedAdapter(val address: String, val name: String)

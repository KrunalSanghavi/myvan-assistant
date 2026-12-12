package io.github.krunalsanghavi.myvan

import android.app.Application
import android.content.Context
import io.github.krunalsanghavi.myvan.core.bluetooth.AdapterUnavailable
import io.github.krunalsanghavi.myvan.core.bluetooth.AdapterConnection
import io.github.krunalsanghavi.myvan.core.data.DeviceSettings
import io.github.krunalsanghavi.myvan.core.data.MyVanDatabase
import io.github.krunalsanghavi.myvan.core.data.RoomCheckpointStore
import io.github.krunalsanghavi.myvan.core.data.RoomDriveRepository
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import io.github.krunalsanghavi.myvan.core.testing.FakeVanTransport
import io.github.krunalsanghavi.myvan.service.logger.LoggerController
import io.github.krunalsanghavi.myvan.service.logger.LoggerDeps
import io.github.krunalsanghavi.myvan.core.bluetooth.AdapterPairing
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfig
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import io.github.krunalsanghavi.myvan.service.logger.ChargingJob
import io.github.krunalsanghavi.myvan.core.sync.GarageData
import io.github.krunalsanghavi.myvan.core.sync.SyncController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/** Wires the app together by hand: a handful of singletons don't need a DI framework yet. */
class AppGraph(private val context: Context) : LoggerDeps {
    val db by lazy { MyVanDatabase.open(context) }
    // Each saved drive syncs shortly after, once there is a network (section 4).
    override val drives: DriveRepository by lazy { RoomDriveRepository(db, onAdded = SyncController::soon) }
    override val checkpoints: CheckpointStore by lazy { RoomCheckpointStore(db) }
    val settings by lazy { DeviceSettings(context) }
    val garageData by lazy { GarageData(db) }
    override val config: StateFlow<DeviceConfig> get() = settings.config
    private val garageAsk by lazy { GarageAsk(context, garageData) }

    // The hands-free assistant's deeper questions go to the Garage's Ask, run without a screen.
    override suspend fun askGarage(question: String): Assistant.GarageAnswer? = garageAsk.ask(question)

    override suspend fun connect(scope: CoroutineScope, attempt: Int, demo: Boolean): ByteTransport {
        if (demo) return FakeVanTransport(scope, System::currentTimeMillis)
        val a = settings.config.value.adapter ?: throw AdapterUnavailable("Pick your adapter first.")
        // The first quick tries connect directly; after that, wait for the adapter to come in range.
        return AdapterConnection.connect(context, a.address, a.name, autoConnect = attempt >= 4)
    }

    /** Turns the auto-start triggers on or off to match the settings (section 3). */
    fun applyTriggers() {
        val c = settings.config.value
        c.adapter?.let { AdapterPairing.watch(context, it.address, on = c.autoStart) }
        if (c.autoStart && c.startOnCharge) ChargingJob.schedule(context) else ChargingJob.cancel(context)
    }
}

class MyVanApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        LoggerController.init(this, graph)
        SyncController.init(this, graph.db, packageManager.getPackageInfo(packageName, 0).versionName ?: "android")
        graph.applyTriggers()
    }
}

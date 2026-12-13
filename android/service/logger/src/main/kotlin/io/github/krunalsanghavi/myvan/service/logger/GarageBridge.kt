package io.github.krunalsanghavi.myvan.service.logger

import io.github.krunalsanghavi.myvan.core.obd.AdapterLink
import io.github.krunalsanghavi.myvan.core.obd.GarageAdapter
import io.github.krunalsanghavi.myvan.core.obd.LinkStopped
import io.github.krunalsanghavi.myvan.core.obd.VanInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The Garage page's way to the adapter (section 5), while the logger is connected. The page is shown only
 * when parked; [GarageAdapter] also checks the speed on every request and lets the lease go when moving.
 */
object GarageBridge {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    @Volatile private var adapter: GarageAdapter? = null

    /** A Garage problem must never stop the logger: if the page's adapter can't be set up, the Garage just stays offline. */
    internal fun attach(link: AdapterLink, info: VanInfo, onReading: (String, Double) -> Unit) {
        adapter = try {
            GarageAdapter(link, info, parked = { (LoggerController.state.value.values["speed"] ?: 0.0) < 1.0 }, onReading = onReading)
        } catch (e: IllegalArgumentException) {
            null
        }
        _connected.value = adapter != null
    }

    internal fun detach() {
        adapter?.release()
        adapter = null
        _connected.value = false
    }

    /** The reply to one command line from the page, or null when the logger isn't connected. */
    suspend fun send(line: String): String? {
        val a = adapter ?: return null
        return try {
            a.send(line)
        } catch (e: LinkStopped) {
            null
        }
    }

    fun release() {
        adapter?.release()
    }
}

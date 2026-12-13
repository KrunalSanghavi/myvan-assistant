package io.github.krunalsanghavi.myvan.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.domain.Format
import io.github.krunalsanghavi.myvan.core.domain.SessionState
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import io.github.krunalsanghavi.myvan.core.domain.VanSession
import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.text.DateFormat
import java.util.Date

data class HomeUiState(
    val session: SessionState = SessionState(),
    /** The adapter picked in Setup, or null. */
    val adapterName: String? = null,
    val lastDrive: DriveSummary? = null,
)

class HomeViewModel(private val session: VanSession, drives: DriveRepository, adapterName: Flow<String?>) : ViewModel() {
    val state: StateFlow<HomeUiState> = combine(session.state, adapterName, drives.drives.map { it.firstOrNull() }) { s, a, d ->
        HomeUiState(s, a, d)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun stop() = session.stop()
}

/** What the buttons do. Picking the adapter and asking for permissions need an activity, so the app handles them. */
class HomeActions(
    val pickAdapter: () -> Unit,
    val start: () -> Unit,
    val tryDemo: () -> Unit,
    val stop: () -> Unit,
)

@Composable
/** [version] is the app's version (for example "0.1.66 (99bede9)"), shown at the bottom so the owner can tell which build is installed. */
fun HomeScreen(state: HomeUiState, actions: HomeActions, modifier: Modifier = Modifier, version: String = "") {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(15_000); now = System.currentTimeMillis() }
    }
    val s = state.session
    val running = s.status !is SessionStatus.Idle
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(if (s.demo && running) "Demo van" else "My van", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        Text(
            statusText(state, now),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (running && s.values.isNotEmpty()) LiveValues(s.values)
        LastDrive(state.lastDrive)
        when {
            running -> Button(onClick = actions.stop, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Stop") }
            state.adapterName == null -> {
                Button(onClick = actions.pickAdapter, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Pick your adapter") }
                Text(
                    "Plug the adapter into the van and turn the van on. Android shows nearby Bluetooth devices: pick the adapter " +
                        "(often named OBDII, IOS-Vlink, vLinker or OBDLink).",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            else -> {
                Button(onClick = actions.start, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Start recording") }
                Text(
                    "Recording keeps going with the screen off. A notification shows while it runs; tap Stop there or here.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = actions.pickAdapter, modifier = Modifier.heightIn(min = 48.dp)) { Text("Change adapter (${state.adapterName})") }
            }
        }
        if (!running) {
            OutlinedButton(onClick = actions.tryDemo, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Try the demo van") }
        }
        Text(
            "Readings are guidance, not a guarantee. Everything stays on this phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (version.isNotEmpty()) Text("MyVan Assistant $version", style = MaterialTheme.typography.bodySmall)
    }
}

private fun statusText(state: HomeUiState, now: Long): String = when (val st = state.session.status) {
    is SessionStatus.Idle -> st.message ?: if (state.adapterName == null) "Pick your adapter to start." else "Not recording."
    SessionStatus.Connecting -> "Connecting to the adapter…"
    SessionStatus.WaitingForEngine -> "Connected. Recording starts when the engine runs."
    is SessionStatus.Recording -> "Recording this drive · ${Format.duration((now - st.since) / 1000.0)}" +
        if (st.gapSec >= 1) " · ${Format.duration(st.gapSec)} missed" else ""
    is SessionStatus.Reconnecting -> "Lost the adapter. Reconnecting…" + (st.why?.let { "\n$it" } ?: "")
}

@Composable
private fun LiveValues(v: Map<String, Double>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Value("Speed", v["speed"]?.let(Format::speed), "mph")
            Value("Engine speed", v["rpm"]?.let { "%.0f".format(it) }, "rpm")
            Value("Coolant", v["ect"]?.let(Format::temp), "°F")
            Value("Battery", v["batt"]?.let(Format::volts), "V")
        }
    }
}

@Composable
private fun Value(label: String, value: String?, unit: String) {
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(if (value == null) "—" else "$value $unit", style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun LastDrive(d: DriveSummary?) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Last drive recorded", style = MaterialTheme.typography.titleMedium)
            if (d == null) {
                Text("None yet. Drives longer than 2 minutes are saved.", style = MaterialTheme.typography.bodyMedium)
            } else {
                val parts = listOfNotNull(
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(d.t)),
                    Format.duration(d.dur.toDouble()),
                    d.km?.let(Format::distance),
                )
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                Text(
                    d.gapSec?.let { "${Format.duration(it.toDouble())} not recorded" } ?: "Fully recorded",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

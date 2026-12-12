package io.github.krunalsanghavi.myvan.feature.drives

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.domain.Format
import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.text.DateFormat
import java.util.Date

class DrivesViewModel(drives: DriveRepository) : ViewModel() {
    val drives: StateFlow<List<DriveSummary>> = drives.drives.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

private fun whenText(t: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t))

/** The list of drives, then one drive's detail. The proof the logger works (section C). */
@Composable
fun DrivesScreen(drives: List<DriveSummary>, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    val picked = drives.firstOrNull { it.t == open }
    if (picked != null) {
        BackHandler { open = null }
        DriveDetail(picked, onBack = { open = null }, modifier = modifier)
        return
    }
    Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("Drives", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 20.dp).semantics { heading() })
        if (drives.isEmpty()) {
            Text("No drives yet. Drives longer than 2 minutes are saved here.", style = MaterialTheme.typography.bodyLarge)
            return
        }
        LazyColumn {
            items(drives, key = { it.t }) { d ->
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = d.t }.padding(vertical = 12.dp)
                        .semantics(mergeDescendants = true) {},
                ) {
                    Text(whenText(d.t), style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(
                            d.km?.let(Format::distance), Format.duration(d.dur.toDouble()), Format.mpg(d.km, d.fuelL),
                            d.gapSec?.let { "${Format.duration(it.toDouble())} not recorded" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun DriveDetail(d: DriveSummary, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val rows = listOf(
        "Started" to whenText(d.t),
        "Driving time" to Format.duration(d.dur.toDouble()),
        "Recorded" to (d.gapSec?.let { "${Format.duration(it.toDouble())} not recorded (the adapter was out of reach)" } ?: "All of it"),
        "Distance" to (d.km?.let(Format::distance) ?: "—"),
        "Fuel used" to (d.fuelL?.let { "%.2f gal".format(it / 3.78541) } ?: "Not available (no airflow reading)"),
        "Fuel economy" to (Format.mpg(d.km, d.fuelL) ?: "—"),
        "Idle time" to (d.idleSec?.let { Format.duration(it.toDouble()) } ?: "—"),
        "Cost" to (d.cost?.let { "$%.2f".format(it) } ?: "—"),
        "Battery before starting" to (d.restV?.let { "%.2f V".format(it) } ?: "—"),
        "Battery while cranking" to (d.crankV?.let { "%.2f V".format(it) } ?: "—"),
        "Charging voltage" to (d.runV?.let { "%.2f V".format(it) } ?: "—"),
        "Warm-up time" to (d.warmup?.let { Format.duration(it) } ?: "—"),
        "Hottest coolant" to (d.maxEct?.let { "${Format.temp(it)} °F" } ?: "—"),
        "Warm idle speed" to (d.rpmIdle?.let { "%.0f rpm".format(it) } ?: "—"),
        "Fuel trims at idle (long term)" to listOfNotNull(d.ltft1?.let { "bank 1 %+.1f%%".format(it) }, d.ltft2?.let { "bank 2 %+.1f%%".format(it) }).joinToString(", ").ifEmpty { "—" },
    )
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back to drives") }
        Text("Drive", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        for ((k, v) in rows) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(k, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(v, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
        }
        Text("Fuel is estimated from the airflow sensor; expect it within about 10% of the pump.", style = MaterialTheme.typography.bodySmall)
    }
}

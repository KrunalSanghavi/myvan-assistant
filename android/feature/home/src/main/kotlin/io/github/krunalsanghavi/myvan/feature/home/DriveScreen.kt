package io.github.krunalsanghavi.myvan.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.krunalsanghavi.myvan.core.domain.Format
import io.github.krunalsanghavi.myvan.core.domain.SessionState
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus

/**
 * The only screen while the van moves (section 5): four numbers, one status line, one alert. No buttons,
 * scrolling, lists, text entry or animation. It appears and goes away by itself.
 */
@Composable
fun DriveScreen(s: SessionState, modifier: Modifier = Modifier) {
    val v = s.values
    val alert = s.alerts.firstOrNull { it.crit } ?: s.alerts.firstOrNull()
    Column(modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            when (s.status) {
                is SessionStatus.Reconnecting -> "Lost the adapter. Reconnecting…"
                is SessionStatus.Recording -> "Recording this drive"
                else -> "Connected"
            },
            style = MaterialTheme.typography.titleMedium,
        )
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Big("Speed", v["speed"]?.let(Format::speed), "mph", Modifier.weight(1f))
            Big("Engine", v["rpm"]?.let { "%.0f".format(it) }, "rpm", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Big("Coolant", v["ect"]?.let(Format::temp), "°F", Modifier.weight(1f))
            Big("Battery", v["batt"]?.let(Format::volts), "V", Modifier.weight(1f))
        }
        Box(
            Modifier.fillMaxWidth().background(
                when { alert == null -> MaterialTheme.colorScheme.surfaceVariant; alert.crit -> MaterialTheme.colorScheme.errorContainer; else -> Color(0xFFFFE08A) },
                RoundedCornerShape(12.dp),
            ).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(
                alert?.title ?: "No problems found",
                style = MaterialTheme.typography.headlineSmall,
                color = when { alert == null -> MaterialTheme.colorScheme.onSurfaceVariant; alert.crit -> MaterialTheme.colorScheme.onErrorContainer; else -> Color(0xFF3D2E00) },
            )
        }
    }
}

@Composable
private fun Big(label: String, value: String?, unit: String, modifier: Modifier) {
    Column(
        modifier.fillMaxSize().semantics(mergeDescendants = true) { contentDescription = "$label ${value ?: "no reading"} $unit" },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, style = MaterialTheme.typography.titleLarge)
        Text(value ?: "—", fontSize = 64.sp, fontWeight = FontWeight.Bold)
        Text(unit, style = MaterialTheme.typography.titleMedium)
    }
}

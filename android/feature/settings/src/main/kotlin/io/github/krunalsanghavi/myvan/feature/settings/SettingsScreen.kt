package io.github.krunalsanghavi.myvan.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfig
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfigStore
import kotlinx.coroutines.flow.StateFlow

class SettingsViewModel(store: DeviceConfigStore) : ViewModel() {
    val config: StateFlow<DeviceConfig> = store.config
}

/** What the controls do. Most need Android or Bluetooth, so the app carries them out. */
class SettingsActions(
    val changeAdapter: () -> Unit,
    val pickHeadUnit: () -> Unit,
    val setAutoStart: (Boolean) -> Unit,
    val setStartOnCharge: (Boolean) -> Unit,
    val setSleepAdapter: (Boolean) -> Unit,
    val openBatterySettings: () -> Unit,
)

@Composable
fun SettingsScreen(c: DeviceConfig, actions: SettingsActions, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })

        Section("Adapter")
        Text(c.adapter?.name ?: "No adapter picked yet.", style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(onClick = actions.changeAdapter, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (c.adapter == null) "Pick your adapter" else "Change adapter")
        }

        HorizontalDivider()
        Section("Start by itself")
        Toggle(
            "Record every drive by itself",
            "Starts when the adapter wakes up with the van. Keep this phone in the van, charging.",
            c.autoStart, enabled = c.adapter != null, onChange = actions.setAutoStart,
        )
        Text("Also start when this phone joins the van's Bluetooth", style = MaterialTheme.typography.bodyLarge)
        Text(c.headUnit?.name ?: "Not set. Pair this phone with the van's Bluetooth (HandsFreeLink) first, then pick it here.", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = actions.pickHeadUnit, enabled = c.autoStart, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (c.headUnit == null) "Pick the van's Bluetooth" else "Change")
        }
        Toggle(
            "Also start when the phone starts charging",
            "Only if the van's USB port turns off with the van. It can take a minute or two to start.",
            c.startOnCharge, enabled = c.autoStart, onChange = actions.setStartOnCharge,
        )

        HorizontalDivider()
        Section("When the engine is off for 5 minutes")
        Toggle(
            "Put the adapter to sleep",
            "Saves the van's battery. Some adapters only wake again when unplugged, so leave this off until you've seen yours wake up by itself.",
            c.sleepAdapter, enabled = true, onChange = actions.setSleepAdapter,
        )

        HorizontalDivider()
        Section("Battery")
        Text(
            "Some phones close apps in the background. If drives stop partway, set MyVan's battery use to Unrestricted.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = actions.openBatterySettings, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open MyVan's battery settings") }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}

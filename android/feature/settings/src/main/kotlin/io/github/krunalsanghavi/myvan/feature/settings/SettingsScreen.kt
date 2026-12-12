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
import android.text.format.DateUtils
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import io.github.krunalsanghavi.myvan.core.domain.CloudSync
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfig
import io.github.krunalsanghavi.myvan.core.domain.SyncState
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
    val setSpeak: (String) -> Unit,
    val testVoice: () -> Unit,
    /** Hands-free assistant: on or off (asks for the microphone first), its names, and a short listening test. */
    val setAssistant: (Boolean) -> Unit = {},
    val setAssistantNames: (name: String, aliases: List<String>) -> Unit = { _, _ -> },
    val tryAssistant: () -> Unit = {},
    val signIn: () -> Unit,
    val sync: CloudSync,
)

@Composable
fun SettingsScreen(c: DeviceConfig, sync: SyncState, actions: SettingsActions, modifier: Modifier = Modifier, version: String = "", assistantTest: String? = null) {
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
        Section("Spoken alerts")
        Text(
            "The phone says alerts out loud, like \"Warning. Coolant running hot.\" It turns music down while it speaks. Each alert is said once, and critical ones every 2 minutes while they last.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Column(Modifier.selectableGroup()) {
            for ((value, label) in listOf("off" to "Off", "critical" to "Critical only", "all" to "All alerts")) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = c.speak == value, role = Role.RadioButton) { actions.setSpeak(value) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = c.speak == value, onClick = null)
                    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        OutlinedButton(onClick = actions.testVoice, modifier = Modifier.heightIn(min = 48.dp)) { Text("Test the voice") }

        HorizontalDivider()
        AssistantSection(c, actions, assistantTest)

        HorizontalDivider()
        SyncSection(sync, actions)

        HorizontalDivider()
        Section("Battery")
        Text(
            "Some phones close apps in the background. If drives stop partway, set MyVan's battery use to Unrestricted.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = actions.openBatterySettings, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open MyVan's battery settings") }

        // The app's own build, so the owner can tell test builds apart. (The Garage shows the web app's version.)
        if (version.isNotEmpty()) Text("MyVan app version $version", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SyncSection(s: SyncState, actions: SettingsActions) {
    Section("Cloud sync")
    Text(
        "Keeps drives and service records the same on this phone and the MyVan web app, through a hidden folder in your own Google Drive. Only MyVan can see it. Nothing is sent until you sign in.",
        style = MaterialTheme.typography.bodyMedium,
    )
    if (s.account == null) {
        Button(onClick = actions.signIn, enabled = !s.busy, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (s.busy) "Waiting for Google…" else "Sign in with Google")
        }
    } else {
        Text("Signed in as ${s.account}", style = MaterialTheme.typography.bodyLarge)
        Text(
            s.lastSync?.let { "Last synced " + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) } ?: "Not synced yet",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Syncs by itself after each drive and every 15 minutes when online, even while recording.", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = actions.sync::syncNow, enabled = !s.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (s.busy) "Syncing…" else "Sync now") }
            OutlinedButton(onClick = actions.sync::signOut, enabled = !s.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Sign out") }
        }
    }
    s.message?.let {
        Text(
            it, style = MaterialTheme.typography.bodyMedium,
            color = if (s.warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (s.canReplace) {
        var sure by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { if (sure) actions.sync.replaceCloudCopy() else sure = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (sure) "Tap again to replace it" else "Replace the Google Drive copy with this phone's data")
        }
    }
    if (s.account != null) Passphrase(s, actions.sync)
}

@Composable
private fun Passphrase(s: SyncState, sync: CloudSync) {
    var text by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    Text("Passphrase (optional)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    Text(
        "With a passphrase, your data is scrambled on this phone before it goes to Google. Use the same passphrase as on your other devices. If you forget it, the Google Drive copy can't be read, but the data on your devices is safe.",
        style = MaterialTheme.typography.bodyMedium,
    )
    OutlinedTextField(
        value = text, onValueChange = { text = it; err = null }, singleLine = true,
        label = { Text(if (s.hasPassphrase) "Passphrase is set" else "Choose a passphrase") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        isError = err != null, supportingText = err?.let { e -> { Text(e) } },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = { if (text.length < 6) err = "Use a passphrase of at least 6 characters." else { sync.setPassphrase(text); text = "" } },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Save passphrase") }
        if (s.hasPassphrase) OutlinedButton(onClick = { sync.setPassphrase(null) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove") }
    }
}

@Composable
private fun AssistantSection(c: DeviceConfig, actions: SettingsActions, test: String?) {
    Section("Hands-free assistant")
    Text(
        "Talk to MyVan while you drive. Say \"Hey ${c.assistantName}, how's the battery?\" or \"${c.assistantName}, any warnings?\" " +
            "It listens only while a drive is being recorded. Your voice is turned into words on this phone; nothing is sent anywhere.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Toggle("Listen for its name while driving", "Uses the microphone during drives only.", c.assistant, enabled = true, onChange = actions.setAssistant)
    var name by remember(c.assistantName) { mutableStateOf(c.assistantName) }
    var aliases by remember(c.assistantAliases) { mutableStateOf(c.assistantAliases.joinToString(", ")) }
    val parsed = Assistant.parseAliases(aliases)
    val changed = name.trim() != c.assistantName || parsed != c.assistantAliases
    OutlinedTextField(
        value = name, onValueChange = { name = it.take(30) }, singleLine = true, label = { Text("Its name") },
        isError = name.isBlank(), supportingText = { Text(if (name.isBlank()) "Give it a name." else "One or two everyday words work best.") },
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = aliases, onValueChange = { aliases = it.take(200) }, label = { Text("Other names (optional)") },
        supportingText = { Text("Names the family may use, separated by commas. Up to 8.") },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { actions.setAssistantNames(name.trim(), parsed) }, enabled = changed && name.isNotBlank(),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Save names") }
        OutlinedButton(onClick = actions.tryAssistant, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try it") }
    }
    if (test != null) Text(test, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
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

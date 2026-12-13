package io.github.krunalsanghavi.myvan

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.krunalsanghavi.myvan.core.bluetooth.AdapterPairing
import io.github.krunalsanghavi.myvan.core.domain.BtDevice
import io.github.krunalsanghavi.myvan.feature.drives.DrivesScreen
import io.github.krunalsanghavi.myvan.feature.drives.DrivesViewModel
import io.github.krunalsanghavi.myvan.feature.home.HomeActions
import io.github.krunalsanghavi.myvan.feature.home.HomeScreen
import io.github.krunalsanghavi.myvan.feature.home.HomeViewModel
import io.github.krunalsanghavi.myvan.feature.settings.SettingsActions
import io.github.krunalsanghavi.myvan.feature.settings.SettingsScreen
import io.github.krunalsanghavi.myvan.feature.settings.SettingsViewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import io.github.krunalsanghavi.myvan.core.domain.MotionGate
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import io.github.krunalsanghavi.myvan.core.sync.SyncController
import io.github.krunalsanghavi.myvan.feature.home.DriveScreen
import io.github.krunalsanghavi.myvan.service.logger.AlertVoice
import kotlinx.coroutines.delay
import io.github.krunalsanghavi.myvan.service.logger.LoggerController
import io.github.krunalsanghavi.myvan.service.logger.LoggerService
import io.github.krunalsanghavi.myvan.service.logger.LeoEar
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private val graph get() = (application as MyVanApp).graph

    // Android's own pairing dialog: it scans, so the app needs no scanning or location permission.
    private val pairing = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}

    // Google's own sign-in screen for cloud sync (Play services).
    private val googleSignIn = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { SyncController.finishSignIn(it.data) }

    private var afterPermissions: () -> Unit = {}
    private var afterMic: () -> Unit = {}

    // The hands-free assistant's microphone, asked for only when the owner turns it on or tries it.
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) afterMic() else Toast.makeText(this, "The assistant needs the microphone to hear its name.", Toast.LENGTH_LONG).show()
    }

    private fun withMic(then: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) then()
        else { afterMic = then; micPermission.launch(Manifest.permission.RECORD_AUDIO) }
    }

    private var assistantTest by mutableStateOf<String?>(null)
    private var testEar: LeoEar? = null
    private val handler = Handler(Looper.getMainLooper())

    /** Settings' "Try it": listens for 10 seconds and says what it heard and whether that wakes the assistant. */
    private fun tryAssistant() = withMic {
        val c = graph.settings.config.value
        testEar?.stop()
        handler.removeCallbacksAndMessages(null)
        assistantTest = "Listening… say \"Hey ${c.assistantName}\" and a question."
        val ear = LeoEar(this, onHeard = { text ->
            val cfg = graph.settings.config.value
            val w = Assistant.wake(text, Assistant.names(cfg.assistantName, cfg.assistantAliases))
            assistantTest = if (w != null) {
                val r = Assistant.answer(w.question, LoggerController.state.value, System.currentTimeMillis(), cfg.assistantName)
                "Heard \"$text\". That wakes it." + if (r is Assistant.Reply.Say) " It would say: \"${r.text}\"" else ""
            } else {
                "Heard \"$text\". That isn't one of its names at the start. Try again, or add the word it heard as another name."
            }
        }, onProblem = { assistantTest = it })
        testEar = ear
        ear.start()
        handler.postDelayed({
            ear.stop(); testEar = null
            if (assistantTest?.startsWith("Listening") == true) assistantTest = "Didn't hear anything. Check that nothing else is using the microphone, then try again."
        }, 10_000)
    }

    /** With a drive running, tells the logger the app is on screen, so the assistant's microphone can start. */
    private fun wakeLeo() {
        val c = graph.settings.config.value
        if (!c.assistant || LoggerController.state.value.status is SessionStatus.Idle) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        runCatching { startService(Intent(this, LoggerService::class.java).setAction(LoggerService.ACTION_LEO)) }
    }

    // Nearby devices (to reach the adapter) and notifications (to show that recording is on).
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.BLUETOOTH_CONNECT] != false) afterPermissions()
        else Toast.makeText(this, "MyVan needs Nearby devices to reach the adapter.", Toast.LENGTH_LONG).show()
    }

    /** Asks once for what recording needs, then does [then]. */
    private fun withPermissions(then: () -> Unit) {
        val needed = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) then() else { afterPermissions = then; permissions.launch(needed.toTypedArray()) }
    }

    /** The adapter chooser: devices this phone is paired with, or Android's search. */
    private var adapterChoices by mutableStateOf<List<AdapterPairing.Picked>?>(null)

    private fun pickAdapter() = withPermissions {
        // Adapters first ("Android-Vlink", "OBDII", "vLinker"…), then everything else paired with the phone.
        val obd = Regex("obd|vlink|vgate|elm|obdlink|icar|scan", RegexOption.IGNORE_CASE)
        adapterChoices = AdapterPairing.pairedDevices(this).sortedBy { if (obd.containsMatchIn(it.name)) 0 else 1 }
    }

    private fun useAdapter(p: AdapterPairing.Picked) {
        graph.settings.update { it.copy(adapter = BtDevice(p.address, p.name)) }
        graph.applyTriggers()
    }

    /** Android's own companion search: finds Low Energy adapters, and lets the app start when the adapter appears. */
    private fun searchAdapter() {
        AdapterPairing.pick(
            this, mainExecutor,
            launch = { pairing.launch(IntentSenderRequest.Builder(it).build()) },
            onPicked = ::useAdapter,
            onFailed = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
        )
    }

    private fun setAuto(change: (io.github.krunalsanghavi.myvan.core.domain.DeviceConfig) -> io.github.krunalsanghavi.myvan.core.domain.DeviceConfig) {
        graph.settings.update(change)
        graph.applyTriggers()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appVersion = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
        enableEdgeToEdge()
        val g = graph
        val home = HomeActions(
            pickAdapter = ::pickAdapter,
            start = { withPermissions { LoggerController.start(demo = false) } },
            tryDemo = { LoggerController.start(demo = true) },
            stop = { LoggerController.stop() },
        )
        var headUnits by mutableStateOf<List<AdapterPairing.Picked>?>(null)
        val settings = SettingsActions(
            changeAdapter = ::pickAdapter,
            pickHeadUnit = { withPermissions { headUnits = AdapterPairing.pairedDevices(this) } },
            setAutoStart = { on -> if (on) withPermissions { setAuto { it.copy(autoStart = true) } } else setAuto { it.copy(autoStart = false) } },
            setStartOnCharge = { on -> setAuto { it.copy(startOnCharge = on) } },
            setSleepAdapter = { on -> setAuto { it.copy(sleepAdapter = on) } },
            openBatterySettings = {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            },
            setSpeak = { m -> graph.settings.update { it.copy(speak = m) } },
            setAssistant = { on ->
                if (on) withMic { graph.settings.update { it.copy(assistant = true) }; wakeLeo() }
                else graph.settings.update { it.copy(assistant = false) }
            },
            setAssistantNames = { name, aliases -> graph.settings.update { it.copy(assistantName = name, assistantAliases = aliases) } },
            tryAssistant = ::tryAssistant,
            testVoice = {
                voice?.shutdown()
                voice = AlertVoice.test(this)
            },
            signIn = { SyncController.signIn { googleSignIn.launch(IntentSenderRequest.Builder(it).build()) } },
            sync = SyncController,
        )
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                // While the van moves, the Drive screen is the only screen (section 5).
                val session by LoggerController.state.collectAsStateWithLifecycle()
                val gate = remember { MotionGate() }
                // A clock that ticks every 2 s, so the 10-second red-light hold ends even when no reading arrives.
                var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) { while (true) { delay(2_000); clock = System.currentTimeMillis() } }
                val now = maxOf(clock, System.currentTimeMillis())
                val moving = session.status !is SessionStatus.Idle && gate.update(session.values["speed"], now)
                if (moving) {
                    Scaffold { pad -> DriveScreen(session, Modifier.padding(pad)) }
                    return@MaterialTheme
                }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            Tab(tab == 0, "Home", R.drawable.ic_tab_home) { tab = 0 }
                            Tab(tab == 1, "Drives", R.drawable.ic_tab_drives) { tab = 1 }
                            Tab(tab == 2, "Garage", R.drawable.ic_tab_garage) { tab = 2 }
                            Tab(tab == 3, "Settings", R.drawable.ic_tab_settings) { tab = 3 }
                        }
                    },
                ) { pad ->
                    when (tab) {
                        0 -> {
                            val vm: HomeViewModel = viewModel(factory = viewModelFactory {
                                initializer { HomeViewModel(LoggerController, g.drives, g.settings.config.map { it.adapter?.name }) }
                            })
                            val state by vm.state.collectAsStateWithLifecycle()
                            HomeScreen(state, home, Modifier.padding(pad), version = appVersion)
                        }
                        1 -> {
                            val vm: DrivesViewModel = viewModel(factory = viewModelFactory { initializer { DrivesViewModel(g.drives) } })
                            val drives by vm.drives.collectAsStateWithLifecycle()
                            DrivesScreen(drives, Modifier.padding(pad))
                        }
                        2 -> GarageScreen(g.garageData, onHome = { tab = 0 }, modifier = Modifier.padding(pad).fillMaxSize())
                        else -> {
                            val vm: SettingsViewModel = viewModel(factory = viewModelFactory { initializer { SettingsViewModel(g.settings) } })
                            val config by vm.config.collectAsStateWithLifecycle()
                            val sync by SyncController.state.collectAsStateWithLifecycle()
                            SettingsScreen(config, sync, settings, Modifier.padding(pad), version = appVersion, assistantTest = assistantTest)
                        }
                    }
                }
                adapterChoices?.let { list ->
                    AlertDialog(
                        onDismissRequest = { adapterChoices = null },
                        title = { Text("Pick your adapter") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                Text(
                                    "Pair the adapter in the phone's Bluetooth settings first, with the van on. For a vLinker, pair " +
                                        "\"Android-Vlink\" (PIN 1234 or 0000). Then pick it here.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (list.isEmpty()) Text("Nothing is paired with this phone yet.", Modifier.padding(top = 12.dp))
                                for (d in list) {
                                    Text(
                                        d.name,
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { useAdapter(d); adapterChoices = null }.padding(vertical = 12.dp),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                                TextButton(onClick = {
                                    adapterChoices = null
                                    runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Bluetooth settings") }
                                TextButton(onClick = { adapterChoices = null; searchAdapter() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("Search instead (Low Energy adapters)")
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { adapterChoices = null }) { Text("Cancel") } },
                    )
                }
                headUnits?.let { list ->
                    AlertDialog(
                        onDismissRequest = { headUnits = null },
                        title = { Text("The van's Bluetooth") },
                        text = {
                            Column {
                                if (list.isEmpty()) Text("This phone isn't paired with anything yet. Pair it with the van (HandsFreeLink) in the van's phone settings, then try again.")
                                for (d in list) {
                                    Text(
                                        d.name,
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                            setAuto { it.copy(headUnit = BtDevice(d.address, d.name)) }
                                            headUnits = null
                                        }.padding(vertical = 12.dp),
                                    )
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { headUnits = null }) { Text("Cancel") } },
                    )
                }
            }
        }
    }

    private var voice: AlertVoice? = null

    override fun onDestroy() {
        voice?.shutdown()
        testEar?.stop()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        SyncController.soon()   // like the web app: sync when the app is opened
        wakeLeo()
    }
}

@androidx.compose.runtime.Composable
private fun androidx.compose.foundation.layout.RowScope.Tab(selected: Boolean, label: String, icon: Int, onClick: () -> Unit) {
    NavigationBarItem(
        selected = selected, onClick = onClick, label = { Text(label) },
        icon = { Icon(painterResource(icon), contentDescription = null) },
    )
}

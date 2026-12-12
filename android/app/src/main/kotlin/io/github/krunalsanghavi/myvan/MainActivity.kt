package io.github.krunalsanghavi.myvan

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.krunalsanghavi.myvan.core.bluetooth.AdapterPairing
import io.github.krunalsanghavi.myvan.core.data.PairedAdapter
import io.github.krunalsanghavi.myvan.feature.drives.DrivesScreen
import io.github.krunalsanghavi.myvan.feature.drives.DrivesViewModel
import io.github.krunalsanghavi.myvan.feature.home.HomeActions
import io.github.krunalsanghavi.myvan.feature.home.HomeScreen
import io.github.krunalsanghavi.myvan.feature.home.HomeViewModel
import io.github.krunalsanghavi.myvan.service.logger.LoggerController
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private val graph get() = (application as MyVanApp).graph

    // Android's own pairing dialog: it scans, so the app needs no scanning or location permission.
    private val pairing = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}

    // Nearby devices (to reach the adapter) and notifications (to show that recording is on).
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.BLUETOOTH_CONNECT] == true) LoggerController.start(demo = false)
        else Toast.makeText(this, "MyVan needs Nearby devices to reach the adapter.", Toast.LENGTH_LONG).show()
    }

    private fun startRecording() {
        val needed = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) LoggerController.start(demo = false) else permissions.launch(needed.toTypedArray())
    }

    private fun pickAdapter() {
        AdapterPairing.pick(
            this, mainExecutor,
            launch = { pairing.launch(IntentSenderRequest.Builder(it).build()) },
            onPicked = { graph.settings.setAdapter(PairedAdapter(it.address, it.name)) },
            onFailed = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val g = graph
        val actions = HomeActions(
            pickAdapter = ::pickAdapter,
            start = ::startRecording,
            tryDemo = { LoggerController.start(demo = true) },
            stop = { LoggerController.stop() },
        )
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = tab == 0, onClick = { tab = 0 }, label = { Text("Home") },
                                icon = { Icon(painterResource(R.drawable.ic_tab_home), contentDescription = null) },
                            )
                            NavigationBarItem(
                                selected = tab == 1, onClick = { tab = 1 }, label = { Text("Drives") },
                                icon = { Icon(painterResource(R.drawable.ic_tab_drives), contentDescription = null) },
                            )
                        }
                    },
                ) { pad ->
                    when (tab) {
                        0 -> {
                            val vm: HomeViewModel = viewModel(factory = viewModelFactory {
                                initializer { HomeViewModel(LoggerController, g.drives, g.settings.adapter.map { it?.name }) }
                            })
                            val state by vm.state.collectAsStateWithLifecycle()
                            HomeScreen(state, actions, Modifier.padding(pad))
                        }
                        else -> {
                            val vm: DrivesViewModel = viewModel(factory = viewModelFactory { initializer { DrivesViewModel(g.drives) } })
                            val drives by vm.drives.collectAsStateWithLifecycle()
                            DrivesScreen(drives, Modifier.padding(pad))
                        }
                    }
                }
            }
        }
    }
}

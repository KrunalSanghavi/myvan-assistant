package io.github.krunalsanghavi.myvan.core.domain

import kotlinx.coroutines.flow.StateFlow

/** A Bluetooth device the owner picked: its address and name. */
data class BtDevice(val address: String, val name: String)

/**
 * This phone's own settings (never in backups or sync, like the `odxdev:` keys in the web app).
 * Auto-start choices start off safe until the van test (docs/android-architecture.md, section 0) says otherwise.
 */
data class DeviceConfig(
    val adapter: BtDevice? = null,
    /** Start recording by itself when the adapter appears (needs an adapter). */
    val autoStart: Boolean = false,
    /** The van's own Bluetooth (HandsFreeLink): connecting to it is a second trigger. */
    val headUnit: BtDevice? = null,
    /** Start when the phone starts charging (only useful if the van's USB port is off with the van). */
    val startOnCharge: Boolean = false,
    /** Send `ATLP` (adapter low power) when the engine has been off for 5 minutes. Off until the van test shows it wakes again. */
    val sleepAdapter: Boolean = false,
    /** Spoken alerts: "off", "critical" or "all" (off by default, as in the web app). */
    val speak: String = "off",
    /** The hands-free assistant: listens for its name while a drive is being recorded. Off until the owner turns it on. */
    val assistant: Boolean = false,
    /** What it answers to ("Leo"), plus other names the family may use. */
    val assistantName: String = Assistant.DEFAULT_NAME,
    val assistantAliases: List<String> = emptyList(),
)

interface DeviceConfigStore {
    val config: StateFlow<DeviceConfig>
    fun update(change: (DeviceConfig) -> DeviceConfig)
}

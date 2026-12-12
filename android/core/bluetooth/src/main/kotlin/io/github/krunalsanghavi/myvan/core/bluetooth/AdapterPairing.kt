package io.github.krunalsanghavi.myvan.core.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import java.util.concurrent.Executor

/**
 * Picks the adapter with Android's companion pairing dialog (section 3). The system scans, so the app
 * needs no scanning or location permission, and the association later lets the app start by itself
 * when the adapter appears (PR 3).
 */
object AdapterPairing {
    /** A picked adapter: its Bluetooth address and name. */
    data class Picked(val address: String, val name: String)

    /**
     * Asks Android to show its picker. [launch] must start the [IntentSender] (an activity result);
     * [onPicked] or [onFailed] follows.
     */
    fun pick(context: Context, executor: Executor, launch: (IntentSender) -> Unit, onPicked: (Picked) -> Unit, onFailed: (String) -> Unit) {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return onFailed("This phone can't pair companion devices.")
        val request = AssociationRequest.Builder()
            // Both kinds: Bluetooth Low Energy adapters, and classic ones. Dual-mode adapters such as the vLinker
            // appear as two devices ("IOS-Vlink" is the Low Energy side, "Android-Vlink" the classic side).
            .addDeviceFilter(BluetoothLeDeviceFilter.Builder().build())
            .addDeviceFilter(BluetoothDeviceFilter.Builder().build())
            .setSingleDevice(false)
            .build()
        cdm.associate(request, executor, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)

            override fun onAssociationCreated(info: AssociationInfo) {
                val mac = info.deviceMacAddress?.toString()?.uppercase() ?: return onFailed("Android didn't say which adapter was picked.")
                onPicked(Picked(mac, info.displayName?.toString() ?: "OBD adapter"))
            }

            override fun onFailure(error: CharSequence?) = onFailed(error?.toString() ?: "No adapter was picked.")
        })
    }

    /**
     * Asks Android to wake the app when the adapter at [address] appears or goes (auto-start, section 3).
     * Needs the companion association made by [pick].
     */
    @Suppress("DEPRECATION")   // the replacement (ObservingDevicePresenceRequest) needs Android 16; the van phone runs 13
    fun watch(context: Context, address: String, on: Boolean): Boolean {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return false
        return runCatching {
            if (on) cdm.startObservingDevicePresence(address) else cdm.stopObservingDevicePresence(address)
        }.isSuccess
    }

    /** The devices this phone is paired with, for picking the van's own Bluetooth (HandsFreeLink). */
    @SuppressLint("MissingPermission")   // checked first
    fun pairedDevices(context: Context): List<Picked> {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        return adapter.bondedDevices.orEmpty().map { Picked(it.address, it.name ?: it.address) }.sortedBy { it.name.lowercase() }
    }
}

package io.github.krunalsanghavi.myvan.core.bluetooth

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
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
            .addDeviceFilter(BluetoothLeDeviceFilter.Builder().build())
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
}

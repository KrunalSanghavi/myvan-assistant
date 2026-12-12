package io.github.krunalsanghavi.myvan.core.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport

/** Opens the right kind of link for the picked adapter: classic Bluetooth or Bluetooth Low Energy. */
object AdapterConnection {
    enum class Kind { CLASSIC, LOW_ENERGY, BOTH }

    /** What Android knows about the adapter; the name decides when it doesn't ("Android-Vlink" is classic). */
    @SuppressLint("MissingPermission")   // checked first
    fun kind(context: Context, address: String, name: String?): Kind {
        val type = if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)?.type }.getOrNull()
        } else null
        return when (type) {
            BluetoothDevice.DEVICE_TYPE_CLASSIC -> Kind.CLASSIC
            BluetoothDevice.DEVICE_TYPE_LE -> Kind.LOW_ENERGY
            BluetoothDevice.DEVICE_TYPE_DUAL -> Kind.BOTH
            else -> if (name != null && Regex("android|spp", RegexOption.IGNORE_CASE).containsMatchIn(name)) Kind.CLASSIC else Kind.LOW_ENERGY
        }
    }

    /**
     * Connects to the adapter at [address]. A dual-mode adapter at one address is tried over classic Bluetooth
     * first (steadier on Android), then Low Energy. [autoConnect] is for Low Energy's wait-until-in-range.
     */
    suspend fun connect(context: Context, address: String, name: String?, autoConnect: Boolean): ByteTransport =
        when (kind(context, address, name)) {
            Kind.CLASSIC -> ClassicTransport.connect(context, address)
            Kind.LOW_ENERGY -> BleTransport.connect(context, address, autoConnect = autoConnect)
            Kind.BOTH -> try {
                ClassicTransport.connect(context, address)
            } catch (e: AdapterUnavailable) {
                BleTransport.connect(context, address, autoConnect = autoConnect)
            }
        }
}

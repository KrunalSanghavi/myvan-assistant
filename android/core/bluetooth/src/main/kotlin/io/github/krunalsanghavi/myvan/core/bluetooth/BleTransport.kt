package io.github.krunalsanghavi.myvan.core.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** The adapter could not be reached, or is not an OBD adapter. [message] is plain English for the owner. */
class AdapterUnavailable(message: String) : IOException(message)

/**
 * The BLE link to the ELM327 adapter (section 2). Port of `bleTransport` in index.html: the same
 * services in the same order, the first characteristic that notifies for replies, the first that
 * takes writes for requests, and 20-byte writes. One GATT operation at a time.
 *
 * Bytes only: what is sent comes from `ElmSession`, which accepts nothing but `SafeCommand`s.
 * When the link drops, [incoming] closes, which ends the `AdapterLink` at once.
 */
@SuppressLint("MissingPermission")   // connect() checks BLUETOOTH_CONNECT first
class BleTransport private constructor(
    private val gatt: BluetoothGatt,
    private val cb: Callback,
    private val tx: BluetoothGattCharacteristic,
    /** The adapter's Bluetooth name, for screens. */
    val name: String,
) : ByteTransport {
    override val incoming: ReceiveChannel<ByteArray> get() = cb.rx

    private val writeLock = Mutex()
    private val writeType =
        if (tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

    override suspend fun write(bytes: ByteArray) = writeLock.withLock {
        var i = 0
        while (i < bytes.size) {
            writeChunk(bytes.copyOfRange(i, minOf(i + CHUNK, bytes.size)))
            i += CHUNK
        }
    }

    private suspend fun writeChunk(chunk: ByteArray) {
        repeat(20) {
            if (cb.rx.isClosedForReceive) throw AdapterUnavailable("The adapter disconnected.")
            val done = CompletableDeferred<Int>()
            cb.pendingWrite = done
            when (val rc = gatt.writeCharacteristic(tx, chunk, writeType)) {
                BluetoothStatusCodes.SUCCESS -> {
                    val status = done.await()
                    if (status != BluetoothGatt.GATT_SUCCESS) throw AdapterUnavailable("The adapter refused a request (status $status).")
                    return
                }
                BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> delay(10)   // the stack is still busy: try again shortly
                else -> throw AdapterUnavailable("Couldn't send to the adapter (code $rc).")
            }
        }
        throw AdapterUnavailable("The phone's Bluetooth stayed busy.")
    }

    override suspend fun close() {
        cb.shutdown(gatt)
    }

    internal class Callback : BluetoothGattCallback() {
        val rx = Channel<ByteArray>(Channel.UNLIMITED)
        val connected = CompletableDeferred<Unit>()
        val discovered = CompletableDeferred<Unit>()
        @Volatile var pendingDescriptor: CompletableDeferred<Int>? = null
        @Volatile var pendingWrite: CompletableDeferred<Int>? = null
        private val closed = AtomicBoolean(false)

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                // Status 133 and friends included: close the GATT every time, or Android runs out of them.
                shutdown(gatt, "The adapter disconnected (status $status).")
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) discovered.complete(Unit)
            else discovered.completeExceptionally(AdapterUnavailable("Couldn't read the adapter's services (status $status)."))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            pendingDescriptor?.complete(status)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            pendingWrite?.complete(status)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            rx.trySend(value.copyOf())
        }

        fun shutdown(gatt: BluetoothGatt, why: String = "The connection was closed.") {
            if (!closed.compareAndSet(false, true)) return
            val e = AdapterUnavailable(why)
            connected.completeExceptionally(e)
            discovered.completeExceptionally(e)
            pendingDescriptor?.completeExceptionally(e)
            pendingWrite?.completeExceptionally(e)
            rx.close()
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    companion object {
        private const val CHUNK = 20
        private fun short(x: Int): UUID = UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(x))

        /** `BLE_SVCS` in index.html, in the same order. */
        val SERVICES: List<UUID> = listOf(short(0xFFE0), short(0xFFF0), short(0x18F0), UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2"))
        private val CCCD: UUID = short(0x2902)

        /**
         * Connects to the adapter at [address]. [autoConnect] waits for it to come in range (used after the
         * first quick retries fail), so it gets a longer [timeoutMs].
         */
        suspend fun connect(context: Context, address: String, autoConnect: Boolean = false, timeoutMs: Long = if (autoConnect) 60_000 else 10_000): BleTransport {
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                throw AdapterUnavailable("MyVan needs the Nearby devices permission to reach the adapter.")
            }
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw AdapterUnavailable("This phone has no Bluetooth.")
            if (!adapter.isEnabled) throw AdapterUnavailable("Bluetooth is off. Turn it on to reach the adapter.")
            val device = adapter.getRemoteDevice(address)
            val cb = Callback()
            val gatt = device.connectGatt(context.applicationContext, autoConnect, cb, BluetoothDevice.TRANSPORT_LE)
                ?: throw AdapterUnavailable("Couldn't start a Bluetooth connection.")
            try {
                return withTimeout(timeoutMs) { setUp(gatt, cb, device) }
            } catch (e: Throwable) {
                cb.shutdown(gatt)
                if (e is kotlinx.coroutines.TimeoutCancellationException) {
                    throw AdapterUnavailable("Couldn't reach the adapter. Check it's plugged in and the van is on.")
                }
                throw e
            }
        }

        private suspend fun setUp(gatt: BluetoothGatt, cb: Callback, device: BluetoothDevice): BleTransport {
            cb.connected.await()
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            if (!gatt.discoverServices()) throw AdapterUnavailable("Couldn't read the adapter's services.")
            cb.discovered.await()
            var rx: BluetoothGattCharacteristic? = null
            var tx: BluetoothGattCharacteristic? = null
            for (s in SERVICES) {
                val svc = gatt.getService(s) ?: continue
                rx = svc.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 }
                tx = svc.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 }
                if (rx != null && tx != null) break
            }
            if (rx == null || tx == null) {
                throw AdapterUnavailable("This Bluetooth device doesn't look like an OBD adapter. Pick the adapter (often named OBDII, IOS-Vlink, vLinker or OBDLink).")
            }
            gatt.setCharacteristicNotification(rx, true)
            val cccd = rx.getDescriptor(CCCD) ?: throw AdapterUnavailable("The adapter can't send replies.")
            val value = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val done = CompletableDeferred<Int>()
            cb.pendingDescriptor = done
            if (gatt.writeDescriptor(cccd, value) != BluetoothStatusCodes.SUCCESS || done.await() != BluetoothGatt.GATT_SUCCESS) {
                throw AdapterUnavailable("Couldn't turn on the adapter's replies.")
            }
            return BleTransport(gatt, cb, tx, device.name ?: "OBD adapter")
        }
    }
}

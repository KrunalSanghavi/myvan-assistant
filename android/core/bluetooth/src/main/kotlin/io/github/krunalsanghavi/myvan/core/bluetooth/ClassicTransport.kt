package io.github.krunalsanghavi.myvan.core.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The classic Bluetooth link (serial port, SPP) to an ELM327 adapter. Dual-mode adapters such as the Vgate
 * vLinker show up twice: "IOS-Vlink" is their Bluetooth Low Energy side ([BleTransport]) and "Android-Vlink"
 * their classic side, which Android phones handle best. Bytes only, as [BleTransport]: what is sent comes from
 * `ElmSession`, which accepts nothing but `SafeCommand`s. When the link drops, [incoming] closes.
 */
@SuppressLint("MissingPermission")   // connect() checks BLUETOOTH_CONNECT first
class ClassicTransport private constructor(private val socket: BluetoothSocket, val name: String) : ByteTransport {
    private val rx = Channel<ByteArray>(Channel.UNLIMITED)
    private val closed = AtomicBoolean(false)
    private val out = socket.outputStream

    override val incoming: ReceiveChannel<ByteArray> get() = rx

    init {
        val input = socket.inputStream
        thread(name = "myvan-spp-read", isDaemon = true) {
            val buf = ByteArray(1024)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) rx.trySend(buf.copyOf(n))
                }
            } catch (_: IOException) {
                // the link dropped, or close() was called
            } finally {
                shut()
            }
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (closed.get()) throw AdapterUnavailable("The adapter disconnected.")
        try {
            out.write(bytes)
            out.flush()
        } catch (e: IOException) {
            shut()
            throw AdapterUnavailable("The adapter disconnected.")
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) { shut() }

    private fun shut() {
        if (!closed.compareAndSet(false, true)) return
        rx.close()
        runCatching { socket.close() }
    }

    companion object {
        /** The standard serial port service every ELM327 classic adapter offers. */
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

        /** Connects to the classic adapter at [address]. The first time, Android may ask for its PIN (usually 1234 or 0000). */
        suspend fun connect(context: Context, address: String, timeoutMs: Long = 15_000): ClassicTransport {
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                throw AdapterUnavailable("MyVan needs the Nearby devices permission to reach the adapter.")
            }
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw AdapterUnavailable("This phone has no Bluetooth.")
            if (!adapter.isEnabled) throw AdapterUnavailable("Bluetooth is off. Turn it on to reach the adapter.")
            val device = adapter.getRemoteDevice(address)
            return withContext(Dispatchers.IO) {
                // Try the usual secure socket first; some adapters only accept the insecure one.
                val tries = listOf<(BluetoothDevice) -> BluetoothSocket>(
                    { it.createRfcommSocketToServiceRecord(SPP) },
                    { it.createInsecureRfcommSocketToServiceRecord(SPP) },
                )
                var last: Exception? = null
                for (make in tries) {
                    val socket = runCatching { make(device) }.getOrElse { last = it as? Exception; null } ?: continue
                    // connect() blocks and can't be cancelled, so it runs on its own thread; closing the socket ends it.
                    val result = CompletableDeferred<Throwable?>()
                    thread(name = "myvan-spp-connect", isDaemon = true) {
                        try { socket.connect(); result.complete(null) } catch (t: Throwable) { result.complete(t) }
                    }
                    val err = withTimeoutOrNull(timeoutMs) { result.await() }
                    if (err == null && result.isCompleted) return@withContext ClassicTransport(socket, device.name ?: "OBD adapter")
                    runCatching { socket.close() }
                    last = (err as? Exception) ?: IOException("timed out")
                }
                throw AdapterUnavailable(
                    "Couldn't reach the adapter over classic Bluetooth (${last?.message ?: "no answer"}). Check it's plugged in, the van is on, and no other phone is connected to it.",
                )
            }
        }
    }
}

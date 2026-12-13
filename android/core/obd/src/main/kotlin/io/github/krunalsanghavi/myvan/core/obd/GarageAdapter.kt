package io.github.krunalsanghavi.myvan.core.obd

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The adapter as the Garage page sees it (section 5): the web app's own driver talks to this instead of
 * Bluetooth. Setup commands are answered here from the link's state, so the page can never reset or
 * reconfigure the adapter under the logger. Everything else must pass [SafeCommand]'s allowlist (anything
 * else gets the adapter's own "?" for an unknown command) and goes out under one diagnostic lease, taken
 * on the first request and only while [parked]. While the van moves, the lease is let go and nothing is sent.
 * When the lease ends, the link puts the adapter back as the logger set it up.
 */
class GarageAdapter(
    private val link: AdapterLink,
    private val info: VanInfo,
    private val parked: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Speed and coolant read during the lease, so the logger's screens and alerts stay current. */
    private val onReading: (key: String, value: Double) -> Unit = { _, _ -> },
) {
    private var speedAt = Long.MIN_VALUE / 2
    private var ectAt = Long.MIN_VALUE / 2
    private val lock = Mutex()
    private var lease: AdapterLink.Lease? = null

    /** Counts requests refused by the allowlist (shown in tests and logs). */
    var blocked = 0
        private set

    private val restore: List<SafeCommand> = buildList {
        add(SafeCommand.at(SafeCommand.At.RECEIVE_ADDRESS_RESET))
        add(SafeCommand.at(SafeCommand.At.TIMEOUT_200MS))
        add(SafeCommand.at(SafeCommand.At.HEADERS_OFF))
        info.protocolNumber.toIntOrNull(16)?.let { n ->
            add(SafeCommand.protocol(n))
            when (n) {
                6, 8 -> add(SafeCommand.header("7DF"))
                // 29-bit: the ELM takes the priority byte (18) from ATCP, and the rest (DB33F1) from ATSH.
                // An 8-digit ATSH is ELM v2.1 only, and the allowlist refuses it.
                7, 9 -> {
                    add(SafeCommand.at(SafeCommand.At.CAN_PRIORITY_18))
                    add(SafeCommand.header("DB33F1"))
                }
            }
        }
    }

    /** One command line from the page; returns the adapter's reply without the prompt. */
    suspend fun send(line: String): String = lock.withLock {
        val cmd = line.trim().uppercase().replace(" ", "")
        answer(cmd)?.let { return@withLock it }
        if (!parked()) {
            release()
            return@withLock "NO DATA"
        }
        val safe = SafeCommand.parse(cmd) ?: run { blocked++; return@withLock "?" }
        val timeout = if (cmd in SLOW || cmd.startsWith("09") || cmd.startsWith("19")) 6_000L else 3_000L
        repeat(2) {
            val l = lease ?: link.lease(ttlMs = 60_000, restore = restore).also { lease = it }
            try {
                if (!stillParked(l)) {
                    release()
                    return@withLock "NO DATA"
                }
                return@withLock l.send(safe, timeout)
            } catch (e: LeaseExpired) {
                lease = null
            } catch (e: ElmTimeout) {
                return@withLock "NO DATA"
            } catch (e: BusFault) {
                return@withLock "CAN ERROR"
            }
        }
        "NO DATA"
    }

    /**
     * Polling is paused during the lease, so the logger's speed goes stale. Every 2 seconds the lease reads
     * the speed itself and lets go as soon as the van moves; every 10 seconds it also reads the coolant, so
     * an overheating alert still fires during a long finder run (#91).
     */
    private suspend fun stillParked(l: AdapterLink.Lease): Boolean {
        val now = clock()
        if (now - ectAt >= 10_000) {
            ectAt = now
            read(l, 0x05)?.let { onReading("ect", it - 40.0) }
        }
        if (now - speedAt < 2_000) return true
        speedAt = now
        val speed = read(l, 0x0D)?.toDouble() ?: return true
        onReading("speed", speed)
        return speed < 1
    }

    /** Byte A of a mode 01 reply, or null. */
    private suspend fun read(l: AdapterLink.Lease, pid: Int): Int? = try {
        ElmCodec.parse(l.send(SafeCommand.current(pid), 1_000)).firstOrNull { it.bytes.size >= 3 && it.bytes[0] == 0x41 && it.bytes[1] == pid }?.bytes?.get(2)
    } catch (e: ElmTimeout) {
        null
    } catch (e: BusFault) {
        null
    } catch (e: UnableToConnect) {
        null
    }

    /** Ends the lease (the page closed, or the van started moving). Polling resumes. */
    fun release() {
        lease?.release()
        lease = null
    }

    /** Setup the logger has already done, answered without touching the adapter. */
    private fun answer(cmd: String): String? = when (cmd) {
        "ATZ", "ATI" -> info.elmVersion
        "ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0", "ATLP" -> "OK"
        "ATDPN" -> "A" + info.protocolNumber
        else -> null
    }

    private companion object {
        val SLOW = setOf("03", "07", "0A")
    }
}

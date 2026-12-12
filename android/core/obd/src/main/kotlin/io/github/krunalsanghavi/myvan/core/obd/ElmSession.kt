package io.github.krunalsanghavi.myvan.core.obd

import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull

/** The adapter did not finish its answer (the `>` prompt) in time, or would not take the request. */
class ElmTimeout(what: String) : Exception("No answer to $what")

/** The connection to the adapter is gone (the transport closed). */
class TransportClosed : Exception("The connection to the adapter closed")

/**
 * One request, one reply: writes a [SafeCommand] and reads until the ELM327's `>` prompt.
 *
 * After a timeout the adapter may still send the late reply. It must never be taken as the answer to
 * the next command (review item 5), so the next [send] first re-synchronises: it asks the adapter to
 * identify itself (`ATI`) and throws away everything up to that answer. A re-sync can time out too
 * (a BLE stall), so the answers to earlier `ATI`s can still come later, even after the next command.
 * The session counts the `ATI`s not yet answered and drops their answers wherever they turn up: a reply
 * from the van never contains "ELM327". Some never come (the adapter drops a command that arrives while
 * it is busy); then the count only means the filter stays on, which is harmless.
 *
 * Internal: only [AdapterLink] holds the transport. Not thread-safe: it calls from one coroutine.
 */
internal class ElmSession(
    private val transport: ByteTransport,
    private val resyncTimeoutMs: Long = 2000,
) {
    private val buf = StringBuilder()
    private var needsResync = false
    private var unansweredAti = 0

    /**
     * @throws ElmTimeout when the reply (or the re-sync before it) does not arrive in time.
     * @throws TransportClosed when the connection is gone.
     */
    suspend fun send(cmd: SafeCommand, timeoutMs: Long): String {
        if (needsResync) resync()
        drain()
        write(cmd.text, timeoutMs)
        val identifies = cmd.text == AT_RESET || cmd.text == AT_IDENTIFY   // these answers name the ELM327 too
        val reply = withTimeoutOrNull(timeoutMs) {
            var r = readToPrompt()
            while (!identifies && unansweredAti > 0 && isIdentity(r)) {
                unansweredAti--   // an old ATI's answer, not this one
                r = readToPrompt()
            }
            r
        } ?: run { needsResync = true; throw ElmTimeout(cmd.text) }
        if (cmd.text == AT_RESET) unansweredAti = 0   // the adapter restarted
        return reply
    }

    private suspend fun resync() {
        drain()
        write(AT_IDENTIFY, resyncTimeoutMs)
        unansweredAti++
        withTimeoutOrNull(resyncTimeoutMs) {
            while (!isIdentity(readToPrompt())) { /* a late reply: drop it */ }
            unansweredAti--
            true
        } ?: throw ElmTimeout("ATI (re-sync)")
        needsResync = false
    }

    private fun isIdentity(reply: String) = reply.uppercase().contains("ELM327")

    /** A write that hangs (a stalled BLE queue) counts as a timeout. */
    private suspend fun write(text: String, timeoutMs: Long) {
        if (transport.incoming.isClosedForReceive) throw TransportClosed()
        withTimeoutOrNull(timeoutMs) { transport.write((text + "\r").encodeToByteArray()); true }
            ?: run { needsResync = true; throw ElmTimeout(text) }
    }

    /** Drops anything that arrived while no command was waiting. */
    private fun drain() {
        while (true) buf.append((transport.incoming.tryReceive().getOrNull() ?: break).decodeToString())
        val answered = IDENTITY.findAll(buf.toString().uppercase()).count()
        unansweredAti = maxOf(0, unansweredAti - answered)
        buf.clear()
    }

    private companion object {
        val AT_RESET = SafeCommand.at(SafeCommand.At.RESET).text
        val AT_IDENTIFY = SafeCommand.at(SafeCommand.At.IDENTIFY).text
        val IDENTITY = Regex("ELM327")
    }

    private suspend fun readToPrompt(): String {
        while (true) {
            val i = buf.indexOf(">")
            if (i >= 0) {
                val out = buf.substring(0, i)
                buf.delete(0, i + 1)
                return out
            }
            val chunk = try {
                transport.incoming.receive()
            } catch (e: ClosedReceiveChannelException) {
                throw TransportClosed()
            }
            buf.append(chunk.decodeToString())
        }
    }
}

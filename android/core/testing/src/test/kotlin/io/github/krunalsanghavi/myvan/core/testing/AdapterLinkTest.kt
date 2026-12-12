package io.github.krunalsanghavi.myvan.core.testing

import io.github.krunalsanghavi.myvan.core.model.Reading
import io.github.krunalsanghavi.myvan.core.obd.AdapterLink
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import io.github.krunalsanghavi.myvan.core.obd.ElmCodec
import io.github.krunalsanghavi.myvan.core.obd.ElmTimeout
import io.github.krunalsanghavi.myvan.core.obd.LeaseExpired
import io.github.krunalsanghavi.myvan.core.obd.LinkClosed
import io.github.krunalsanghavi.myvan.core.obd.LinkStopped
import io.github.krunalsanghavi.myvan.core.obd.Poller
import io.github.krunalsanghavi.myvan.core.obd.SafeCommand
import io.github.krunalsanghavi.myvan.core.obd.connectVan
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** AdapterLink, ElmSession and Poller against the fake demo van, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class AdapterLinkTest {
    private fun TestScope.van(faults: FaultScript = FaultScript.none) =
        FakeVanTransport(backgroundScope, { testScheduler.currentTime }, faults = faults)

    private fun TestScope.startPolling(link: AdapterLink, supported: Set<Int>): MutableList<Reading> {
        val readings = mutableListOf<Reading>()
        backgroundScope.launch { Poller(link, supported, { testScheduler.currentTime }).readings().collect { readings += it } }
        return readings
    }

    private fun isPoll(cmd: String) = cmd.startsWith("01") || cmd == "ATRV"

    @Test
    fun connectsToTheDemoVan() = runTest {
        val link = AdapterLink(van(), backgroundScope)
        val info = link.connectVan()
        assertEquals("ELM327 v1.5", info.elmVersion)
        assertEquals("6", info.protocolNumber)
        assertEquals(FakeVanTransport.livePids, info.supported.filter { it % 0x20 != 0 && it != 1 }.toSet())
    }

    // Stand-in for acceptance test 6 (the emulator check is manual): the values the demo screen shows change.
    @Test
    fun demoVanValuesChange() = runTest {
        val link = AdapterLink(van(), backgroundScope)
        val readings = startPolling(link, link.connectVan().supported)
        advanceTimeBy(45_000)
        val keys = readings.map { it.key }.toSet()
        assertTrue(keys.containsAll(listOf("speed", "rpm", "ect", "batt")), "got $keys")
        assertTrue(readings.filter { it.key == "speed" }.map { it.value }.distinct().size > 5, "speed should change")
        assertTrue(readings.filter { it.key == "rpm" }.map { it.value }.distinct().size > 5, "rpm should change")
    }

    // Acceptance test 4, part 1
    @Test
    fun leasePausesPollingAndPollingResumesAfterRelease() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        val readings = startPolling(link, link.connectVan().supported)
        advanceTimeBy(2_000)
        assertTrue(readings.isNotEmpty())

        val lease = link.lease(ttlMs = 10_000, restore = listOf(SafeCommand.header("7DF")))
        val mark = van.received.size
        lease.send(SafeCommand.header("DA60F1"))
        lease.send(SafeCommand.diagRead("22F190"))
        advanceTimeBy(5_000)
        val during = van.received.drop(mark)
        assertEquals(listOf("ATSHDA60F1", "22F190"), during, "only the lease's requests while it is held")

        lease.release()
        advanceTimeBy(2_000)
        val after = van.received.drop(mark + during.size)
        assertEquals("ATSH7DF", after.first(), "headers are restored first")
        assertTrue(after.any(::isPoll), "polling resumes")
    }

    // Acceptance test 4, part 2
    @Test
    fun anExpiredLeaseIsReclaimed() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        startPolling(link, link.connectVan().supported)
        val lease = link.lease(ttlMs = 3_000)
        val mark = van.received.size
        advanceTimeBy(2_000)
        assertTrue(link.leased.value)
        assertTrue(van.received.drop(mark).none(::isPoll))

        advanceTimeBy(2_000)   // the screen that took it never came back
        assertFalse(link.leased.value)
        assertFailsWith<LeaseExpired> { lease.send(SafeCommand.diagRead("22F190")) }
        advanceTimeBy(1_000)
        assertTrue(van.received.drop(mark).any(::isPoll), "polling resumes")
    }

    // Acceptance test 4, part 3
    @Test
    fun aLateReplyIsNeverGivenToTheNextCommand() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        link.connectVan()
        van.faults = FaultScript.lateOnce("010C", 500)   // the answer comes 520 ms after the request

        assertFailsWith<ElmTimeout> { link.poll(SafeCommand.current(0x0C), timeoutMs = 300) }
        val reply = link.poll(SafeCommand.current(0x0D), timeoutMs = 2_000)
        val msgs = ElmCodec.parse(reply)
        assertNotNull(ElmCodec.data(msgs, 0x41, 0x0D), "got $reply")
        assertTrue(msgs.none { it.bytes.getOrNull(1) == 0x0C }, "the late engine-speed answer leaked: $reply")
        assertTrue("ATI" in van.received, "the link re-synchronised")

        // And it keeps working.
        assertNotNull(ElmCodec.data(ElmCodec.parse(link.poll(SafeCommand.current(0x0C))), 0x41, 0x0C))
    }

    // Acceptance test 5
    @Test
    fun threeRoundsOfTimeoutsStopAllSending() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        startPolling(link, link.connectVan().supported)
        advanceTimeBy(1_000)
        van.faults = FaultScript.silent   // the adapter goes quiet

        advanceTimeBy(60_000)
        assertTrue(link.stopped.value)
        val sent = van.received.size
        advanceTimeBy(120_000)
        assertEquals(sent, van.received.size, "nothing is sent after stopping")
        assertFailsWith<LinkStopped> { link.control(SafeCommand.at(SafeCommand.At.IDENTIFY)) }
        assertFailsWith<LinkStopped> { link.lease() }
    }

    @Test
    fun busFaultsCountLikeTimeouts() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        link.connectVan()
        van.faults = FaultScript { _, _ -> Fault.Reply("CAN ERROR") }
        repeat(9) { runCatching { link.poll(SafeCommand.current(0x0C)) } }
        assertTrue(link.stopped.value)
    }

    // #91: a re-sync that times out leaves its ATI unanswered; that answer must not become the next reply.
    @Test
    fun aLateIdentityAnswerIsNeverGivenToTheNextCommand() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        link.connectVan()
        var late = true
        var slowAti = 0
        van.faults = FaultScript { _, c ->
            when {
                c == "010C" && late -> { late = false; Fault.Late(500) }
                c == "ATI" && slowAti++ < 2 -> Fault.Late(2_500)   // a BLE stall: each answer comes after 2.5 s
                else -> Fault.None
            }
        }
        assertFailsWith<ElmTimeout> { link.poll(SafeCommand.current(0x0C), timeoutMs = 300) }
        assertFailsWith<ElmTimeout> { link.poll(SafeCommand.current(0x0D)) }   // its re-sync times out
        val reply = link.poll(SafeCommand.current(0x0D))   // the first ATI's answer re-syncs; the second is still coming
        assertFalse("ELM327" in reply.uppercase(), "an old ATI answer leaked: $reply")
        assertNotNull(ElmCodec.data(ElmCodec.parse(reply), 0x41, 0x0D), "got $reply")
    }

    // #91: only answers from the van show the link is healthy.
    @Test
    fun adapterOnlyRepliesDoNotResetTheFaultCount() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope, maxRounds = 1)
        link.connectVan()
        van.faults = FaultScript { _, c -> if (c == "010C") Fault.Silent else Fault.None }
        repeat(3) {
            runCatching { link.poll(SafeCommand.current(0x0C)) }
            if (!link.stopped.value) link.poll(SafeCommand.at(SafeCommand.At.READ_VOLTAGE))   // the adapter answers by itself
        }
        assertTrue(link.stopped.value, "three van timeouts in a row stop the link, ATRV or not")
    }

    @Test
    fun aGoodVanAnswerResetsTheFaultCount() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope, maxRounds = 1)
        link.connectVan()
        var n = 0
        van.faults = FaultScript { _, c -> if (c == "010C" && n++ % 2 == 0) Fault.Silent else Fault.None }
        repeat(6) { runCatching { link.poll(SafeCommand.current(0x0C)) } }
        assertFalse(link.stopped.value)
    }

    // #91: close() must not leave callers waiting, and must put the adapter back as the lease found it.
    @Test
    fun closeFailsWaitingCallersAndRunsTheRestoreCommands() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        link.connectVan()
        val lease = link.lease(restore = listOf(SafeCommand.header("7DF")))
        lease.send(SafeCommand.header("DA60F1"))
        val waiting = async { runCatching { link.poll(SafeCommand.current(0x0C)) } }   // held up by the lease
        val waitingLease = async { runCatching { link.lease() } }
        advanceTimeBy(100)
        link.close()
        assertTrue(waiting.await().exceptionOrNull() is LinkClosed)
        assertTrue(waitingLease.await().exceptionOrNull() is LinkClosed)
        assertEquals("ATSH7DF", van.received.last(), "headers restored before closing")
        assertTrue(link.stopped.value)
        assertFailsWith<LinkClosed> { link.poll(SafeCommand.current(0x0C)) }
    }

    // #91: a lost connection ends the link at once, not after nine timeouts.
    @Test
    fun aClosedTransportEndsTheLinkAtOnce() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        link.connectVan()
        val sent = van.received.size
        van.close()
        assertFailsWith<LinkClosed> { link.poll(SafeCommand.current(0x0C)) }
        assertTrue(link.stopped.value)
        assertEquals(sent, van.received.size)
    }

    @Test
    fun aWriteThatHangsTimesOut() = runTest {
        val stuck = object : ByteTransport {
            override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
            override suspend fun write(bytes: ByteArray) = awaitCancellation()
            override suspend fun close() { incoming.close() }
        }
        val link = AdapterLink(stuck, backgroundScope)
        assertFailsWith<ElmTimeout> { link.control(SafeCommand.at(SafeCommand.At.IDENTIFY), 1_000) }
    }

    // #91: a restore command that fails is sent again; polling must not run with the finder's header.
    @Test
    fun aFailedRestoreCommandIsRetried() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        val readings = startPolling(link, link.connectVan().supported)
        val lease = link.lease(restore = listOf(SafeCommand.header("7DF")))
        lease.send(SafeCommand.header("DA60F1"))
        var first = true
        van.faults = FaultScript { _, c -> if (c == "ATSH7DF" && first) { first = false; Fault.Silent } else Fault.None }
        val mark = van.received.size
        lease.release()
        advanceTimeBy(5_000)
        val after = van.received.drop(mark)
        assertEquals(listOf("ATSH7DF", "ATI", "ATSH7DF"), after.take(3), "re-sync, then the restore again")
        assertTrue(after.drop(3).any(::isPoll), "polling resumes after the restore")
        assertTrue(readings.isNotEmpty())
    }

    // #91: the lease's time-to-live counts from when its last request finished, not when it was queued.
    @Test
    fun theLeaseTimerStartsWhenARequestFinishes() = runTest {
        val van = van()
        val link = AdapterLink(van, backgroundScope)
        link.connectVan()
        val lease = link.lease(ttlMs = 1_000)
        van.faults = FaultScript.lateOnce("22F190", 900)
        lease.send(SafeCommand.diagRead("22F190"), timeoutMs = 2_000)   // finishes about 920 ms after it was queued
        advanceTimeBy(600)
        assertTrue(link.leased.value, "still within 1 s of the request finishing")
        lease.send(SafeCommand.diagRead("22F190"))
    }

    // #91: index.html waits 400 ms after ATZ for the adapter to restart.
    @Test
    fun connectWaitsAfterTheReset() = runTest {
        val van = van()
        AdapterLink(van, backgroundScope).connectVan()
        val atz = van.received.indexOf("ATZ")
        assertTrue(van.receivedAt[atz + 1] - van.receivedAt[atz] >= 400)
    }

    // #91: a PID range that times out ends the scan instead of failing the connection.
    @Test
    fun aTimeoutEndsTheSupportedPidScan() = runTest {
        val van = van(FaultScript { _, c -> if (c == "0120") Fault.Silent else Fault.None })
        val info = AdapterLink(van, backgroundScope).connectVan()
        assertTrue(0x0C in info.supported)
        assertTrue(info.supported.all { it <= 0x20 })
    }
}

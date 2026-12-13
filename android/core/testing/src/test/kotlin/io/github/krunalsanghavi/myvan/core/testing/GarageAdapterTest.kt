package io.github.krunalsanghavi.myvan.core.testing

import io.github.krunalsanghavi.myvan.core.obd.AdapterLink
import io.github.krunalsanghavi.myvan.core.obd.ElmCodec
import io.github.krunalsanghavi.myvan.core.obd.GarageAdapter
import io.github.krunalsanghavi.myvan.core.obd.connectVan
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Garage page's adapter, against the fake demo van in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class GarageAdapterTest {
    @Test
    fun setupIsAnsweredHereAndReadsGoToTheVan() = runTest {
        val van = parkedVan()
        val link = AdapterLink(van, backgroundScope)
        val g = GarageAdapter(link, link.connectVan(resetPauseMs = 10), parked = { true }, clock = { testScheduler.currentTime })
        val before = van.received.size
        assertEquals("ELM327 v1.5", g.send("ATZ"))
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0", "ATLP")) assertEquals("OK", g.send(c))
        assertEquals("A6", g.send("ATDPN"))
        assertEquals(before, van.received.size, "none of the setup reached the adapter")
        val rpm = ElmCodec.parse(g.send("010C")).single().bytes
        assertEquals(listOf(0x41, 0x0C), rpm.take(2))
        assertEquals("010C", van.received.last())
        assertTrue("010D" in van.received.drop(before), "the lease checks the speed itself")
        g.release()
    }

    @Test
    fun onlyTheAllowlistGetsThrough() = runTest {
        val van = parkedVan()
        val link = AdapterLink(van, backgroundScope)
        val g = GarageAdapter(link, link.connectVan(resetPauseMs = 10), parked = { true }, clock = { testScheduler.currentTime })
        g.send("ATRV")   // the lease's own speed and coolant reads happen first
        val before = van.received.size
        for (c in listOf("04", "1001", "1101", "14FFFFFF", "2701", "2EF190", "3101", "ATPP0CSV", "ATMA", "0A00", "ATWS")) assertEquals("?", g.send(c), c)
        assertEquals(11, g.blocked)
        assertEquals(before, van.received.size, "nothing blocked reached the adapter")
        val volts = g.send("ATRV")
        assertTrue(volts.trim().endsWith("V"), volts)
        // Permanent codes (mode 0A) are read-only and on the allowlist (owner, 2026-12-12).
        assertTrue(g.send("0A").replace("\r", "").startsWith("4A"), "the demo van's permanent codes come back")
    }

    @Test
    fun nothingIsSentWhileMovingAndTheLeaseIsLetGo() = runTest {
        var moving = false
        val van = parkedVan()
        val link = AdapterLink(van, backgroundScope)
        val g = GarageAdapter(link, link.connectVan(resetPauseMs = 10), parked = { !moving })
        g.send("0105")
        moving = true
        val before = van.received.size
        assertEquals("NO DATA", g.send("0105"))
        advanceTimeBy(5_000)   // the link puts the adapter back
        val sentAfter = van.received.drop(before)
        assertFalse("0105" in sentAfter, "no read while moving")
        assertTrue(sentAfter.all { it.startsWith("AT") }, "only the restore commands: $sentAfter")
        assertTrue("ATCRA" in sentAfter && "ATSP6" in sentAfter && "ATSH7DF" in sentAfter, "headers put back: $sentAfter")
    }

    // The owner's adapter reported protocol 7 (CAN 29-bit): the restore once asked for ATSH18DB33F1, which the
    // allowlist refuses, and connecting failed with "the van didn't answer" (2026-12-12).
    @Test
    fun a29BitVanGetsTheShortHeaderAndPriority() = runTest {
        val van = FakeVanTransport(backgroundScope, { testScheduler.currentTime }, faults = FaultScript { _, c ->
            when (c) {
                "ATDPN" -> Fault.Reply("A7")
                "010D" -> Fault.Reply("410D00")
                else -> Fault.None
            }
        })
        val link = AdapterLink(van, backgroundScope)
        val info = link.connectVan(resetPauseMs = 10)
        assertEquals("7", info.protocolNumber)
        var moving = false
        val g = GarageAdapter(link, info, parked = { !moving })
        g.send("0105")
        moving = true
        val before = van.received.size
        g.send("0105")
        advanceTimeBy(5_000)
        val sentAfter = van.received.drop(before)
        assertTrue("ATSP7" in sentAfter && "ATCP18" in sentAfter && "ATSHDB33F1" in sentAfter, "29-bit headers put back: $sentAfter")
        assertFalse("ATSH7DF" in sentAfter, "not the 11-bit header: $sentAfter")
    }

    private fun kotlinx.coroutines.test.TestScope.parkedVan(speedHex: () -> String = { "00" }) =
        FakeVanTransport(backgroundScope, { testScheduler.currentTime }, faults = FaultScript { _, c -> if (c == "010D") Fault.Reply("410D" + speedHex()) else Fault.None })

    // #91: polling is paused during a lease, so the lease must notice the van moving by itself.
    @Test
    fun aLongLeaseNoticesTheVanMovingAndKeepsReadingTheCoolant() = runTest {
        var speed = "00"
        val van = parkedVan { speed }
        val link = AdapterLink(van, backgroundScope)
        val seen = mutableListOf<Pair<String, Double>>()
        val g = GarageAdapter(link, link.connectVan(resetPauseMs = 10), parked = { true }, clock = { testScheduler.currentTime }) { k, v -> seen += k to v }
        assertTrue(g.send("0105").startsWith("41"))
        assertTrue(seen.any { it.first == "ect" } && seen.contains("speed" to 0.0), "$seen")
        advanceTimeBy(3_000)
        speed = "30"   // 48 km/h
        assertEquals("NO DATA", g.send("0105"))
        assertTrue(seen.contains("speed" to 48.0))
        advanceTimeBy(5_000)
        assertTrue("ATCRA" in van.received.takeLast(6), "the lease ended and the adapter was put back")
    }
}

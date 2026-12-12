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
        val van = FakeVanTransport(backgroundScope, { testScheduler.currentTime })
        val link = AdapterLink(van, backgroundScope)
        val g = GarageAdapter(link, link.connectVan(resetPauseMs = 10), parked = { true })
        val before = van.received.size
        assertEquals("ELM327 v1.5", g.send("ATZ"))
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0", "ATLP")) assertEquals("OK", g.send(c))
        assertEquals("A6", g.send("ATDPN"))
        assertEquals(before, van.received.size, "none of the setup reached the adapter")
        val rpm = ElmCodec.parse(g.send("010C")).single().bytes
        assertEquals(listOf(0x41, 0x0C), rpm.take(2))
        assertEquals("010C", van.received.last())
        g.release()
    }

    @Test
    fun onlyTheAllowlistGetsThrough() = runTest {
        val van = FakeVanTransport(backgroundScope, { testScheduler.currentTime })
        val link = AdapterLink(van, backgroundScope)
        val g = GarageAdapter(link, link.connectVan(resetPauseMs = 10), parked = { true })
        val before = van.received.size
        for (c in listOf("04", "1001", "1101", "14FFFFFF", "2701", "2EF190", "3101", "ATPP0CSV", "ATMA", "0A", "ATWS")) assertEquals("?", g.send(c), c)
        assertEquals(11, g.blocked)
        assertEquals(before, van.received.size, "nothing blocked reached the adapter")
        val volts = g.send("ATRV")
        assertTrue(volts.trim().endsWith("V"), volts)
    }

    @Test
    fun nothingIsSentWhileMovingAndTheLeaseIsLetGo() = runTest {
        var moving = false
        val van = FakeVanTransport(backgroundScope, { testScheduler.currentTime })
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
}

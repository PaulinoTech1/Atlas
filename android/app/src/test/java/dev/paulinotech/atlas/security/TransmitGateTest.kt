package dev.paulinotech.atlas.security

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App TX/Net Lock must not let a packet leave after the lock's UID TX baseline is taken.
 * The transmit gate makes "check, then send" atomic with respect to enabling the lock.
 */
class TransmitGateTest {
    @Before fun unlocked() = AtlasSecurityGuards.setAirGapMode(false)
    @After fun reset() = AtlasSecurityGuards.setAirGapMode(false)

    @Test
    fun guardedSendRunsWhileUnlocked() {
        assertEquals(42, AtlasSecurityGuards.transmitGuarded("test") { 42 })
    }

    @Test
    fun guardedSendIsRefusedWhileLocked() {
        AtlasSecurityGuards.setAirGapMode(true)
        val sent = AtomicBoolean(false)
        try {
            AtlasSecurityGuards.transmitGuarded("test") { sent.set(true) }
            fail("Expected SecurityException while App TX/Net Lock is on")
        } catch (_: SecurityException) {
        }
        assertFalse("The send block must not run while locked", sent.get())
    }

    @Test
    fun enablingTheLockFromInsideAGuardedSendDoesNotDeadlock() {
        val finished = CountDownLatch(1)
        val worker = Thread {
            AtlasSecurityGuards.transmitGuarded("reentrant") { AtlasSecurityGuards.setAirGapMode(true) }
            finished.countDown()
        }.apply { isDaemon = true }
        worker.start()
        assertTrue("setAirGapMode(true) inside a guarded send must not block", finished.await(5, TimeUnit.SECONDS))
        assertTrue(AtlasSecurityGuards.isAirGapEnabled())
    }

    @Test
    fun enablingTheLockWaitsForAnInFlightSendAndRefusesTheNextOne() {
        val insideSend = CountDownLatch(1)
        val releaseSend = CountDownLatch(1)
        val lockEnabled = CountDownLatch(1)

        val sender = Thread {
            AtlasSecurityGuards.transmitGuarded("in-flight") {
                insideSend.countDown()
                releaseSend.await(5, TimeUnit.SECONDS)
            }
        }
        sender.start()
        assertTrue(insideSend.await(5, TimeUnit.SECONDS))

        val locker = Thread {
            AtlasSecurityGuards.setAirGapMode(true)
            lockEnabled.countDown()
        }
        locker.start()

        // While the send is in flight the lock cannot engage, so its baseline cannot precede the packet.
        assertFalse("Lock engaged while a permitted send was still in flight",
            lockEnabled.await(300, TimeUnit.MILLISECONDS))
        assertFalse(AtlasSecurityGuards.isAirGapEnabled())

        releaseSend.countDown()
        assertTrue("Lock did not engage after the in-flight send finished",
            lockEnabled.await(5, TimeUnit.SECONDS))
        sender.join(5_000)
        locker.join(5_000)
        assertTrue(AtlasSecurityGuards.isAirGapEnabled())

        val sentAfterLock = AtomicBoolean(false)
        try {
            AtlasSecurityGuards.transmitGuarded("after-lock") { sentAfterLock.set(true) }
            fail("Expected SecurityException after the lock engaged")
        } catch (_: SecurityException) {
        }
        assertFalse(sentAfterLock.get())
    }
}

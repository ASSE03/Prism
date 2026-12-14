package com.prism.music.sync.control

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The phone's sync controls as screens get them: nothing is built until a pairing or an action needs it (review item 4). */
class DeferredSyncControlTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pairings = MemorySyncPairings()
    private val made = AtomicInteger()
    private val mainThread = Thread.currentThread()
    @Volatile private var madeOn: Thread? = null
    private val real = PendingSyncControl(pairings)
    private val control = DeferredSyncControl(pairings, scope) { madeOn = Thread.currentThread(); made.incrementAndGet(); real }

    @After fun end() { scope.cancel() }

    private fun until(cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    @Test fun nothingPairedBuildsNothing() {
        // What Settings → Sync reads, with nothing paired.
        assertTrue(control.pairedPeers.value.isEmpty())
        assertEquals(SyncState.Idle, control.state.value)
        assertEquals(null, control.lastSynced(SyncPeer("x", "X")))
        Thread.sleep(200)
        assertEquals(0, made.get())
        assertFalse(control.made)
    }

    @Test fun aPairingBuildsItOnceOffTheCallersThread() {
        val pc = SyncPeer("pc", "Made-up PC")
        pairings.pair(pc.id, "made-up-key")
        pairings.mark(pc)
        assertTrue(until { control.made })
        control.syncNow()
        control.firstSync(pc)
        assertTrue(until { real.syncNows == 1 && real.firstSyncs == listOf(pc) })
        assertEquals(1, made.get())
        assertTrue(madeOn != mainThread)
        // Its state follows the real one's.
        real.setState(SyncState.Done(pc))
        assertTrue(until { control.state.value == SyncState.Done(pc) })
    }

    @Test fun anActionBuildsItWhenNeeded() {
        control.syncNow()
        assertTrue(until { real.syncNows == 1 })
        assertEquals(1, made.get())
    }
}

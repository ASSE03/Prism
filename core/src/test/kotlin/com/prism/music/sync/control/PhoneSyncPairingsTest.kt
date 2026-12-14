package com.prism.music.sync.control

import com.prism.music.core.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's sync marks beside its Connect pairings ("connect_handoff": k:, n:, y:) and the once-only offer flag. */
class PhoneSyncPairingsTest {
    private val prefs = MemoryStore(mapOf("me" to "phone-1", "k:pc-1" to "aa", "n:pc-1" to "Prism on DESK", "k:tv-1" to "bb", "n:tv-1" to "Living room"))

    @Test fun onlyAPairedDeviceIsMarkedAndItsNameComesFromThePairing() {
        val p = PhoneSyncPairings(prefs)
        p.mark(SyncPeer("pc-1", "ignored"))
        p.mark(SyncPeer("nobody", "Nobody"))
        assertEquals(listOf(SyncPeer("pc-1", "Prism on DESK")), p.peers.value)
        assertEquals("aa", p.keyFor("pc-1"))
        assertNull(p.keyFor("tv-1"))
        assertEquals("1", prefs.getString("y:pc-1"))
        // Read again from the prefs (a restart).
        assertEquals(listOf(SyncPeer("pc-1", "Prism on DESK")), PhoneSyncPairings(prefs).peers.value)
    }

    @Test fun forgettingRemovesThePairingAndTheMark() {
        val p = PhoneSyncPairings(prefs)
        p.mark(SyncPeer("pc-1", ""))
        p.forget("pc-1")
        assertTrue(p.peers.value.isEmpty())
        assertNull(prefs.getString("k:pc-1"))
        assertNull(prefs.getString("y:pc-1"))
        // The other pairing stays.
        assertEquals("bb", prefs.getString("k:tv-1"))
    }

    @Test fun aMarkWithoutItsPairingIsNotListed() {
        prefs.putString("y:gone", "1")
        assertTrue(PhoneSyncPairings(prefs).peers.value.isEmpty())
    }

    @Test fun whichPairingsBecomeSyncPairings() {
        // Settings → Sync's QR (y=1) to a computer: yes; the sign-in page's QR: only after the sign-in.
        assertTrue(PhoneSyncPairings.afterLinkPair(computer = true, syncAsked = true))
        assertFalse(PhoneSyncPairings.afterLinkPair(computer = true, syncAsked = false))
        assertFalse(PhoneSyncPairings.afterLinkPair(computer = false, syncAsked = true))
        assertTrue(PhoneSyncPairings.afterSignIn(computer = true))
        assertFalse(PhoneSyncPairings.afterSignIn(computer = false))
    }

    @Test fun theOfferFlagIsTakenOnceEvenAcrossRestarts() {
        assertTrue(PhoneSyncPairings.offerOnce(prefs).take())
        assertFalse(PhoneSyncPairings.offerOnce(prefs).take())
        val once = PhoneSyncPairings.offerOnce(prefs)
        assertFalse(once.take())
    }
}

class SyncTypingTest {
    @Test fun addressesAsAComputerShowsThem() {
        assertEquals("192.168.1.5" to SyncTyping.DEFAULT_PORT, SyncTyping.hostAndPort(" 192.168.1.5 "))
        assertEquals("192.168.1.5" to 47322, SyncTyping.hostAndPort("192.168.1.5:47322"))
        assertNull(SyncTyping.hostAndPort("192.168.1.5:0"))
        assertNull(SyncTyping.hostAndPort("192.168.1.5:abc"))
        assertNull(SyncTyping.hostAndPort(""))
        assertNull(SyncTyping.hostAndPort("http://x/"))
        assertEquals("fe80::1" to SyncTyping.DEFAULT_PORT, SyncTyping.hostAndPort("fe80::1"))
    }
}

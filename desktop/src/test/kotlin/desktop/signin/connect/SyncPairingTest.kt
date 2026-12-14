package desktop.signin.connect

import com.prism.music.sync.control.PendingSyncControl
import com.prism.music.sync.control.SyncPeer
import desktop.signin.FakeSignIn
import desktop.signin.SignInController
import desktop.signin.SignInStore
import desktop.test.TestSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

/**
 * Phone/desktop sync's setup on the computer (plan-sync.md section Q), end to end on 127.0.0.1 with the phone's
 * protocol ([ProposedPhone]): one scan at the sign-in page pairs, signs in, records a sync pairing and starts the first
 * sync with that phone; a signed-in computer pairs for sync from Settings → Sync without a sign-in; forgetting keeps
 * the sign-in.
 */
class SyncPairingTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var store: SignInStore
    private lateinit var pairings: PairingStore
    private lateinit var control: PendingSyncControl
    private lateinit var c: SignInController

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        store = SignInStore(TestSettings.fresh(), dir)
        pairings = PairingStore(dir)
        control = PendingSyncControl(pairings.asSyncPairings())
        c = SignInController(
            store, pairings, bind = InetAddress.getLoopbackAddress(), port = 0, address = { "127.0.0.1" },
            name = "Prism on TEST-PC", allowLoopback = true, syncControl = control,
        )
    }

    @After fun tearDown() { if (::c.isInitialized) c.close() }

    private val port: Int get() = c.receiver.port!!

    /** The receiver records after answering the phone: waits briefly for it. */
    private fun soon(check: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + 3_000
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(20)
        return check()
    }

    @Test fun theSignInPagesScanPairsSignsInAndStartsTheFirstSync() {
        c.openPhone()
        val link = c.link()!!
        // Sign in and sync: s=1 for the sign-in, y=1 for sync (it becomes a sync pairing once the sign-in is taken).
        assertTrue(link, "&s=1&y=1" in link)
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        // Paired, not signed in yet: not a sync pairing, nothing started.
        Thread.sleep(200)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())

        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null } is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        val peer = SyncPeer(phone.device, "Test Pixel")
        assertTrue(soon { control.firstSyncs.isNotEmpty() })
        assertTrue(pairings.isSync(phone.device))
        assertEquals(listOf(peer), c.sync.pairedPeers.value)
        assertEquals(listOf(peer), control.firstSyncs)
        // The transport gets the pairing's own key: no second pairing.
        assertEquals(phone.keys[pairings.device], c.syncPairings.keyFor(phone.device))
        // Kept sealed across starts.
        assertTrue(PairingStore(dir).isSync(phone.device))
    }

    /**
     * Both sides: the phone's own record (PhoneSyncPairings over its "connect_handoff" prefs, with Handoff's rules:
     * afterLinkPair / afterSignIn) beside the computer's, after the sign-in page's scan. Each lists the other, with the
     * same pairing key; the phone's playlists offer is asked once.
     */
    @Test fun bothSidesRecordTheSyncPairingAfterTheSignInPagesScan() {
        c.openPhone()
        val link = java.net.URI(c.link()!!)
        val query = link.rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        val phone = ProposedPhone()
        val prefs = com.prism.music.core.MemoryStore()
        val phonePairings = com.prism.music.sync.control.PhoneSyncPairings(prefs)
        val phoneControl = PendingSyncControl(phonePairings)
        var offers = 0
        val phoneSetup = com.prism.music.sync.control.SyncSetup(
            phonePairings, { phoneControl }, { com.prism.music.sync.control.MirrorOffer { offers++ } },
            com.prism.music.sync.control.PhoneSyncPairings.offerOnce(prefs),
        )
        fun keep(r: ProposedPhone.Result) {
            // What Handoff.savePairing writes once the pairing is proved.
            val done = r as ProposedPhone.Result.Done
            prefs.putString("k:${done.device}", phone.keys[done.device]!!)
            prefs.putString("n:${done.device}", "Prism on TEST-PC")
            phonePairings.refresh()
        }
        val paired = phone.ask(port, ProposedPhone.Ask.Pair) { query["c"] } as ProposedPhone.Result.Done
        keep(paired)
        val computer = paired.kind == "computer"
        val syncAsked = query["y"] == "1"
        if (com.prism.music.sync.control.PhoneSyncPairings.afterLinkPair(computer, syncAsked && query["s"] != "1")) phoneSetup.paired(SyncPeer(paired.device, "Prism on TEST-PC"))
        assertTrue("the sign-in page's QR pairs for sync only after the sign-in", phonePairings.peers.value.isEmpty())
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null } is ProposedPhone.Result.Done)
        if (com.prism.music.sync.control.PhoneSyncPairings.afterSignIn(computer, syncAsked)) phoneSetup.paired(SyncPeer(paired.device, "Prism on TEST-PC"))

        assertTrue(soon { pairings.isSync(phone.device) })
        assertEquals(listOf(SyncPeer(pairings.device, "Prism on TEST-PC")), phonePairings.peers.value)
        assertEquals(listOf(SyncPeer(phone.device, "Test Pixel")), c.sync.pairedPeers.value)
        assertEquals(c.syncPairings.keyFor(phone.device), phonePairings.keyFor(pairings.device))
        assertEquals(listOf(SyncPeer(pairings.device, "Prism on TEST-PC")), phoneControl.firstSyncs)
        assertEquals(listOf(SyncPeer(phone.device, "Test Pixel")), control.firstSyncs)
        assertEquals(1, offers)
    }

    @Test fun pairingAloneOnTheSignInPageIsNoSyncPairing() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(300)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(c.sync.pairedPeers.value.isEmpty())
        assertNull(c.syncPairings.keyFor(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
    }

    @Test fun aSignedInComputerPairsForSyncFromSettingsWithoutSigningInAgain() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        val before = store.current()
        c.openSyncPairing()
        val link = c.syncLink()!!
        assertTrue(link, "&y=1" in link && "s=1" !in link)
        assertNotNull(c.typedAddress())
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.isNotEmpty() })
        assertEquals(listOf(SyncPeer(phone.device, "Test Pixel")), control.firstSyncs)
        assertTrue(pairings.isSync(phone.device))
        assertEquals(before, store.current())
        c.closeSyncPairing()
        assertNull(c.receiver.port)
    }

    /** The sign-in page and Settings → Sync share one listener: closing either leaves it on for the other. */
    @Test fun theSharedListenerStopsOnlyWhenNeitherScreenNeedsIt() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openPhone()
        c.openSyncPairing()
        val p = port
        // Settings → Sync goes: the sign-in page still listens, on the same port, and still pairs a phone.
        c.closeSyncPairing()
        assertTrue(c.listening)
        assertEquals(p, c.receiver.port)
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        // Only a pairing for the sign-in page now (Sync's QR is gone): no sync pairing without the sign-in.
        Thread.sleep(200)
        assertFalse(pairings.isSync(phone.device))
        // The other order: Sync opens again (a second open of it counts once), the sign-in page goes.
        c.openSyncPairing()
        c.openSyncPairing()
        c.closePhone()
        assertTrue(c.listening)
        val other = ProposedPhone(device = "phone-two")
        assertTrue(other.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { pairings.isSync("phone-two") })
        // The last one goes: listening stops.
        c.closeSyncPairing()
        assertFalse(c.listening)
        assertNull(c.receiver.port)
    }

    @Test fun forgettingTheDeviceRemovesTheSyncPairingButNotTheSignIn() {
        c.openPhone()
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value }
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null }
        assertTrue(soon { pairings.isSync(phone.device) })
        val peer = c.sync.pairedPeers.value.single()
        c.sync.forget(peer)
        assertTrue(c.sync.pairedPeers.value.isEmpty())
        assertNull(pairings.secretFor(phone.device))
        assertTrue(store.signedIn)
        assertFalse(PairingStore(dir).isSync(phone.device))
    }

    @Test fun pairingAgainKeepsTheSyncMark() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value }
        assertTrue(soon { pairings.isSync(phone.device) })
        c.closeSyncPairing()
        c.openPhone()
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(pairings.isSync(phone.device))
        assertEquals(phone.keys[pairings.device], c.syncPairings.keyFor(phone.device))
    }

    /** Item 1: signed out, Settings → Sync's QR signs this computer in and syncs (s=1&y=1), as the sign-in page's. */
    @Test fun settingsSyncQrSignsASignedOutComputerIn() {
        c.openSyncPairing()
        assertTrue(c.syncLink()!!.let { "&s=1&y=1" in it })
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(200)
        // Paired only: no sync pairing until the sign-in (the phone's side waits for it too).
        assertFalse(pairings.isSync(phone.device))
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null } is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        assertTrue(soon { pairings.isSync(phone.device) })
        // Signed in now: the same panel's QR (with its fresh code) is y=1 alone.
        c.openSyncPairing()
        assertTrue(soon { c.syncLink() != null })
        assertTrue(c.syncLink()!!.let { "&y=1" in it && "s=1" !in it })
    }

    /** Item 5: a phone paired before (not for sync) proving its key while Sync's QR shows is no sync pairing. */
    @Test fun anAlreadyPairedPhoneReconnectingIsNoSyncPairing() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(300) // the receiver finishes that connection (its Ok) before Sync's QR opens
        assertFalse(pairings.isSync(phone.device))
        c.openSyncPairing()
        // The phone keeps its key, so this only proves it (no code): not a new pairing.
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { error("no code: paired already") } is ProposedPhone.Result.Done)
        Thread.sleep(300)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
        // A fresh pairing with the code (what the phone's Handoff does for a sync link) is.
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { pairings.isSync(phone.device) })
    }

    /** Item 4: both signed in to different YouTube accounts: refused, with why; the same account: a sync pairing. */
    @Test fun differentAccountsAreRefusedAndTheSameAccountSyncs() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        val mine = com.prism.music.sync.control.SyncAccount.key(FakeSignIn.plain["data_sync_id"], FakeSignIn.plain["account_email"])!!
        c.openSyncPairing()
        val other = ProposedPhone().apply { account = "another-account" }
        assertTrue(other.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertEquals(false, other.lastSameAccount)
        assertTrue(soon { c.syncProblem.value != null })
        assertEquals(com.prism.music.tr(com.prism.music.R.string.device_sync_other_account, "Test Pixel"), c.syncProblem.value)
        assertFalse(pairings.isSync(other.device))
        // The proofs say nothing else: a different nonce each time, never the account itself.
        val same = ProposedPhone(device = "phone-same").apply { account = mine }
        c.openSyncPairing() // a fresh code for the next phone (the panel does it by itself)
        assertTrue(same.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertEquals(true, same.lastSameAccount)
        assertTrue(soon { pairings.isSync("phone-same") })
        assertNull(c.syncProblem.value)
        // A phone that's signed out (no proof) is fine: Prism's own data isn't the account's.
        val out = ProposedPhone(device = "phone-out")
        c.openSyncPairing() // a fresh code for the next phone (the panel does it by itself)
        assertTrue(out.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertNull(out.lastSameAccount)
        assertTrue(soon { pairings.isSync("phone-out") })
    }

    /** Item 4: a sign-in to another account drops this computer's sync marks; signing out alone keeps them. */
    @Test fun anotherAccountDropsTheMarksAndSigningOutKeepsThem() {
        c.openPhone()
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value }
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null }
        assertTrue(soon { pairings.isSync(phone.device) })
        // Signing out: kept (and across a restart).
        assertTrue(c.signOut())
        assertTrue(pairings.isSync(phone.device))
        // The same account again: kept.
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        assertTrue(pairings.isSync(phone.device))
        // Another account: dropped (the Connect pairing stays; sync needs a new scan).
        val another = FakeSignIn.tagged.mapValues { (k, v) -> if (k == "data_sync_id" || k == "account_email") v.replace("1234567890", "999").replace("listener", "someone") else v }
        assertTrue(store.signInFromTagged(another) is desktop.signin.SignInResult.Done)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(c.sync.pairedPeers.value.isEmpty())
        assertNotNull(pairings.secretFor(phone.device))
        assertFalse(PairingStore(dir).isSync(phone.device))
    }

    @Test fun anOldPairingsFileStillOpens() {
        // A file written before sync (no "sync" field) reads as plain pairings.
        pairings.save("old-phone", "Old Pixel", "ab".repeat(32))
        val again = PairingStore(dir)
        assertEquals(mapOf("old-phone" to "Old Pixel"), again.paired())
        assertFalse(again.isSync("old-phone"))
        again.markSync("old-phone")
        assertEquals(listOf(SyncPeer("old-phone", "Old Pixel")), PairingStore(dir).syncPeers.value)
        // A device that isn't paired can't be marked.
        again.markSync("nobody")
        assertFalse(again.isSync("nobody"))
    }
}

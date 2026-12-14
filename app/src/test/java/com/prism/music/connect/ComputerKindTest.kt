package com.prism.music.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A "computer" kind in Prism Connect (1.8.9.6, plan 2.1): a phone signs a computer in (never "Bring your Prism"), a
 * device that sends no kind (an older phone or TV) pairs on the transcript it always had, and a kind that only one side
 * counts fails closed.
 */
class ComputerKindTest {
    private class Device(
        override val name: String, override val device: String,
        override val isTv: Boolean = false, override val kind: String = if (isTv) "tv" else "phone",
    ) : HandoffLocal {
        val secrets = ConcurrentHashMap<String, String>()
        @Volatile var code: String? = null
        val signIns = CopyOnWriteArrayList<Map<String, String>>()
        /** What each device proved to be ([HandoffLocal.proved]), in order. */
        val proved = CopyOnWriteArrayList<Pair<String, String>>()
        override fun proved(device: String, kind: String) { proved += device to kind }
        override fun secretFor(device: String) = secrets[device]
        override fun savePairing(device: String, name: String, secret: String) { secrets[device] = secret }
        override fun forget(device: String) { secrets.remove(device) }
        override fun showCode(code: String?, from: String) = Unit
        override fun pairingCode(from: String): String? = code
        override fun snapshot(): HandoffSnapshot? = null
        override fun takeOver(s: HandoffSnapshot, from: String): String? = null
        override fun stepAside() = Unit
        override fun signIn(values: Map<String, String>, account: String, from: String): String? { signIns += values; return null }
    }

    private fun <T> session(receiver: Device, run: (HLink) -> T): T {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val peer = HandoffPeer(receiver)
        val t = thread { runCatching { server.accept().use { s -> HLink(s).use { peer.serve(it) } } } }
        try {
            return HLink(Socket(InetAddress.getLoopbackAddress(), server.localPort)).use(run)
        } finally {
            t.join(10_000)
            server.close()
        }
    }

    private val values = mapOf("cookie" to "s:SAPISID=abc")

    @Test fun aComputerGetsTheSignInAndNeverBring() {
        val pc = Device("My PC", "pc-1", kind = "computer").apply { code = "482913" }
        val phone = Device("Pixel", "phone-1")
        val paired = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } }
        assertEquals(HandoffResult.Done(peer = LinkPeer("pc-1", "My PC", tv = false, computer = true)), paired)
        val r = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a")) { error("no code") } }
        assertEquals(HandoffResult.Done(), r)
        assertEquals(values, pc.signIns.single())
        // Bring and Follow stay TV-only.
        val bring = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Bring(BringSource(1, "ab".repeat(32)) { error("never read") })) { null } }
        assertTrue("$bring", bring is HandoffResult.Failed)
        val follow = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Follow(FollowState(emptyList(), 0, false))) { null } }
        assertTrue("$follow", follow is HandoffResult.Failed)
    }

    @Test fun bothSidesNoteWhatTheOtherProvedToBe() {
        // Home-network sync keeps only a phone and a computer in step: each side learns the other's kind from a pairing.
        val pc = Device("My PC", "pc-1", kind = "computer").apply { code = "482913" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        assertEquals(listOf("pc-1" to "computer"), phone.proved)
        assertEquals(listOf("phone-1" to "phone"), pc.proved)
        // On every later connection too (a pairing made before kinds were noted is learned then).
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Now) { null } } is HandoffResult.Playing)
        assertEquals("computer", phone.proved.last().second)
        assertEquals("phone", pc.proved.last().second)
        // A caller that doesn't prove its key is never noted.
        val stranger = Device("Stranger", "s-1").apply { secrets["pc-1"] = "00".repeat(32) }
        assertTrue(session(pc) { HandoffPeer(stranger).request(it, HandoffRequest.Now) { null } } !is HandoffResult.Done)
        assertTrue(pc.proved.none { it.first == "s-1" })
        assertTrue(stranger.proved.isEmpty())
        // A TV says it's a TV.
        val tv = Device("TV", "tv-1", isTv = true).apply { code = "135790" }
        assertTrue(session(tv) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { tv.code } } is HandoffResult.Done)
        assertEquals("tv-1" to "tv", phone.proved.last())
    }

    @Test fun afterPairingAComputerEndsInTheSignInAskNeverBring() {
        val pc = LinkPeer("pc-1", "PC", tv = false, computer = true)
        val tv = LinkPeer("tv-1", "TV", tv = true)
        val phone = LinkPeer("p-1", "Phone", tv = false)
        assertEquals(Handoff.AfterPair.SIGN_IN, Handoff.afterPair(pc, signInAsked = true, loggedIn = true))
        // No sign-in to give, or none asked for: a computer gets nothing (a TV would be offered Bring).
        assertEquals(Handoff.AfterPair.NOTHING, Handoff.afterPair(pc, signInAsked = true, loggedIn = false))
        assertEquals(Handoff.AfterPair.NOTHING, Handoff.afterPair(pc, signInAsked = false, loggedIn = true))
        assertEquals(Handoff.AfterPair.BRING, Handoff.afterPair(tv, signInAsked = false, loggedIn = true))
        assertEquals(Handoff.AfterPair.SIGN_IN, Handoff.afterPair(tv, signInAsked = true, loggedIn = true))
        assertEquals(Handoff.AfterPair.NOTHING, Handoff.afterPair(phone, signInAsked = true, loggedIn = true))
    }

    @Test fun aPeerWithoutAKindUsesTodaysTranscript() {
        val p = HandoffPeer(Device("x", "x"))
        val today = "v${Handoff.VERSION}|cd|rd|ck|rk|cn|rn|01"
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true))
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "", ""))
        // One side's kind alone changes nothing (old phones and TVs pair as before)...
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "phone", ""))
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "", "tv"))
        // ...and both together are bound in.
        assertEquals("$today|k:phone,tv", p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "phone", "tv"))
    }

    @Test fun newAndOldDevicesStillPairAndSignInATv() {
        val oldTv = Device("Old TV", "tv-1", isTv = true, kind = "").apply { code = "135790" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(oldTv) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { oldTv.code } } is HandoffResult.Done)
        assertEquals(HandoffResult.Done(), session(oldTv) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a")) { null } })
        // An old phone (no kind) with a new computer.
        val pc = Device("PC", "pc-1", kind = "computer").apply { code = "246810" }
        val oldPhone = Device("Old phone", "old-1", kind = "")
        assertTrue(session(pc) { HandoffPeer(oldPhone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        // An old device that is not a TV never counts as a computer: a sign-in to it is refused as before.
        val oldOther = Device("Old phone 2", "o2", kind = "")
        assertTrue(session(oldOther) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a")) { null } } is HandoffResult.Failed)
    }

    /** A hand-made caller: [kindSent] in its hello, its proof over a transcript with [kindProved] (null: no kind). */
    private fun rawCall(receiver: Device, pairingKey: ByteArray, callerDevice: String, kindSent: String, kindProved: String?): HMsg? =
        session(receiver) { link ->
            val mine = X25519.newPrivateKey()
            val myKey = LinkKeys.hex(X25519.publicKey(mine))
            val nonce = LinkKeys.hex(LinkKeys.nonce())
            link.send(HMsg.Hello("Pixel", callerDevice, Handoff.VERSION, myKey, nonce, false, kindSent))
            val ch = link.read() as HMsg.Challenge
            val t = HandoffPeer(Device("x", "x")).transcript(callerDevice, ch.device, myKey, ch.key, nonce, ch.nonce, false, ch.tv, kindProved ?: "", if (kindProved != null) ch.kind else "")
            link.send(HMsg.Auth(LinkKeys.proof(pairingKey, "c", t)))
            link.read()
        }

    @Test fun aKindOnOneSideAloneFailsClosed() {
        val pc = Device("PC", "pc-1", kind = "computer").apply { code = "112233" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        val key = LinkKeys.unhex(phone.secrets["pc-1"]!!)
        assertNotNull(key)
        // Control: a hand-made caller that says "phone" and proves over the matching transcript is let in.
        assertTrue(rawCall(pc, key!!, "phone-1", kindSent = "phone", kindProved = "phone") is HMsg.AuthOk)
        // Says a kind, proves over the old transcript (a kind stripped or added in the middle): refused.
        assertTrue(rawCall(pc, key, "phone-1", kindSent = "phone", kindProved = null) is HMsg.Denied)
        // Says nothing, proves over a transcript with a kind: refused.
        assertTrue(rawCall(pc, key, "phone-1", kindSent = "", kindProved = "phone") is HMsg.Denied)
    }

    @Test fun helloAndChallengeWithoutAKindStillDecode() {
        val hello = HWire.decode("""{"t":"hello","name":"Old","device":"o-1","version":2,"key":"ab","nonce":"cd","tv":true}""")
        assertEquals("", (hello as HMsg.Hello).kind)
        assertTrue(hello.tv)
        val ch = HWire.decode("""{"t":"challenge","name":"Old","device":"o-1","nonce":"cd","key":"ab"}""")
        assertEquals("", (ch as HMsg.Challenge).kind)
        // And a kind round-trips.
        assertEquals("computer", (HWire.decode(HWire.encode(HMsg.Challenge("PC", "pc", "n", "k", false, "computer"))) as HMsg.Challenge).kind)
    }
}

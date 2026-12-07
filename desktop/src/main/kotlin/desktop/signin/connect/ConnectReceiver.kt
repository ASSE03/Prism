package desktop.signin.connect

import com.prism.music.R
import com.prism.music.connect.HLink
import com.prism.music.connect.HMsg
import com.prism.music.connect.HWire
import com.prism.music.connect.Handoff
import com.prism.music.connect.HandoffPeer
import com.prism.music.connect.Lan
import com.prism.music.connect.LinkGate
import com.prism.music.connect.LinkKeys
import com.prism.music.connect.PairingCode
import com.prism.music.connect.Passkey
import com.prism.music.connect.SealedChannel
import com.prism.music.connect.X25519
import com.prism.music.tr
import desktop.signin.Account
import desktop.signin.SignInResult
import desktop.signin.SignInStore
import desktop.signin.SignInStrings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder

/** What happened on the link lately, for the sign-in page. */
sealed interface ConnectNote {
    data class Paired(val from: String) : ConnectNote
    data class SignedIn(val from: String, val account: Account) : ConnectNote
    data class Refused(val from: String, val reason: String) : ConnectNote
    /** A phone whose Prism can't send a sign-in to a computer yet: it was told to update. */
    data class PhoneTooOld(val from: String) : ConnectNote
}

/**
 * The computer's side of Prism Connect, for signing in from the phone (plan D5). While the sign-in page is open it
 * listens on the Connect port and takes, from a phone on this network:
 * - a pairing, with the six-digit code shown here (in the QR link too), checked in the protocol's twenty rounds;
 * - then the phone's sign-in, only from a phone that proved its pairing, every line sealed (the shared link code:
 *   [HLink], [LinkKeys], [Passkey], [SealedChannel], [X25519]).
 * Nothing else: a move, a remote's button, a Look, "Bring your Prism" are all turned down.
 *
 * It never says it is a TV. Its challenge carries `"kind":"computer"`, a field today's phones skip (their JSON ignores
 * unknown keys), and it asks the phone for its own kind: a phone that sends none has a Prism that can't send a sign-in
 * to a computer, and is told to update ([SignInStrings.PHONE_TOO_OLD]) instead of pairing to no end. When both sides
 * say a kind, the kinds are bound into the handshake's transcript (see [transcript]), the way the TV flags are.
 * The phone-side change this needs is in the branch's report (HandoffProtocol, HandoffPeer, Handoff).
 */
class ConnectReceiver(
    private val store: SignInStore,
    private val pairings: PairingStore,
    /** The name phones show for this computer. */
    val name: String = defaultName(),
    private val handshakeMs: Long = HandoffPeer.HANDSHAKE_MS,
    private val pairWaitMs: Int = HandoffPeer.PAIR_WAIT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    /** A fresh sign-in arrived and was kept (the page then fills in what the phone didn't send). */
    private val onSignedIn: (Account) -> Unit = {},
) {
    private val code = PairingCode()
    /** The code a phone types (or reads from the QR link) to pair; null when not taking pairings. */
    val pairingCode: StateFlow<String?> = code.value

    private val _note = MutableStateFlow<ConnectNote?>(null)
    val note: StateFlow<ConnectNote?> = _note.asStateFlow()

    @Volatile private var server: ServerSocket? = null
    private val links = LinkGate(MAX_LINKS, MAX_LINKS_PER_ADDRESS) { s -> serve(s) }
    private val pairAsks = HashMap<String, java.util.ArrayDeque<Long>>()

    /** The port it listens on, or null when it isn't. */
    val port: Int? get() = server?.localPort

    /**
     * Starts listening on [port] (the Connect port; any free one when that's taken) at [bind] (null: every address;
     * tests pass 127.0.0.1) and opens a pairing code. The port, or null when it couldn't listen.
     */
    @Synchronized fun start(bind: InetAddress? = null, port: Int = Handoff.PORT): Int? {
        server?.let { reopen(); return it.localPort }
        val ss = runCatching { ServerSocket(port, 50, bind) }.getOrNull()
            ?: runCatching { ServerSocket(0, 50, bind) }.getOrNull()
            ?: return null
        server = ss
        code.open()
        _note.value = null
        Thread({
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                // Only the local network (as the phone's own server): a home network's private addresses, or this PC's own networks.
                val from = s.inetAddress
                if (from == null || (!Lan.isLocal(from) && !Lan.sameNetwork(from, Lan.ownNetworks()))) { runCatching { s.close() }; continue }
                links.take(s)
            }
        }, "prism-connect-accept").apply { isDaemon = true }.start()
        return ss.localPort
    }

    /** A fresh code (to pair another phone, or after one paired). */
    fun reopen(): String = code.open()

    /** Takes no more pairings, but still listens for a paired phone's sign-in. */
    fun closePairing() = code.close()

    /** Stops listening and puts the code away; connections being served end on their own deadlines. */
    @Synchronized fun stop() {
        code.close()
        runCatching { server?.close() }
        server = null
    }

    /** One connection, blocking (the accept loop runs it on a thread of its own). */
    fun serve(socket: Socket) {
        runCatching { socket.tcpNoDelay = true }
        val link = HLink(socket)
        try {
            serve(socket, link)
        } catch (_: Exception) {
            // A dropped or junk connection: nothing to do.
        } finally {
            link.close()
        }
    }

    private fun serve(socket: Socket, link: HLink) {
        link.deadline(handshakeMs)
        link.timeout(8_000)
        // The hello is read as it came (HLink would drop the fields it doesn't know, the phone's kind among them).
        // Nothing else is on the way until the challenge goes back, so HLink's own reader starts after it.
        val helloLine = readRawLine(socket.getInputStream(), HLink.PLAIN_MAX_LINE) ?: return
        val hello = HWire.decode(helloLine) as? HMsg.Hello ?: return
        val theirKind = kindOf(helloLine)
        val theirKey = LinkKeys.unhex(hello.key)
        if (hello.version != Handoff.VERSION || theirKey?.size != 32 || hello.nonce.length != 32) {
            link.send(HMsg.Denied(tr(R.string.both_devices_need_the_latest_prism))); return
        }
        val them = hello.name.trim().take(60).ifBlank { tr(R.string.another_device) }
        if (theirKind.isEmpty()) {
            link.send(HMsg.Denied(SignInStrings.PHONE_TOO_OLD))
            _note.value = ConnectNote.PhoneTooOld(them)
            return
        }
        val mine = X25519.newPrivateKey()
        val myKey = LinkKeys.hex(X25519.publicKey(mine))
        val nonce = LinkKeys.hex(LinkKeys.nonce())
        val me = pairings.device
        sendRaw(socket, challengeLine(me, nonce, myKey))
        val shared = X25519.shared(mine, theirKey) ?: return
        val t = transcript(hello.device, me, hello.key, myKey, hello.nonce, nonce, hello.tv, false, theirKind, KIND)

        val pairingKey: ByteArray = when (val m = link.read()) {
            is HMsg.Auth -> {
                val key = pairings.secretFor(hello.device)?.let(LinkKeys::unhex)
                if (key == null || !LinkKeys.same(LinkKeys.proof(key, "c", t).toByteArray(), m.mac.toByteArray())) {
                    Thread.sleep(400)
                    link.send(HMsg.Denied(SignInStrings.NOT_PAIRED_ANY_MORE.format(them, name), unpaired = true))
                    return
                }
                key
            }
            HMsg.PairRequest -> {
                val closed = HMsg.Denied(SignInStrings.NOT_PAIRING.format(name))
                val c = code.value.value ?: run { link.send(closed); return }
                if (!pairAllowed(link.remote)) { link.send(HMsg.Denied(SignInStrings.TOO_MANY_TRIES)); return }
                var ended = false
                try {
                    link.send(HMsg.EnterCode)
                    link.deadline(pairWaitMs + handshakeMs)
                    link.timeout(pairWaitMs)
                    val matched = confirmCode(link, c, own = X25519.publicKey(mine), other = theirKey)
                    ended = true
                    if (!code.ended(c, matched)) {
                        Thread.sleep(700)
                        link.send(HMsg.Denied(SignInStrings.CODE_DIDNT_MATCH))
                        return
                    }
                    val key = LinkKeys.pairingKey(shared, t)
                    pairings.save(hello.device, them, LinkKeys.hex(key))
                    link.send(HMsg.Paired)
                    link.deadline(handshakeMs)
                    link.timeout(10_000)
                    // The phone now proves the new key, as on any later connection.
                    val proof = link.read() as? HMsg.Auth ?: return
                    if (!LinkKeys.same(LinkKeys.proof(key, "c", t).toByteArray(), proof.mac.toByteArray())) return
                    key
                } finally {
                    if (!ended) code.ended(c, false)
                }
            }
            else -> return
        }
        // Proved: a paired phone, no longer a stranger on a deadline.
        link.deadline(0)
        link.send(HMsg.AuthOk(LinkKeys.proof(pairingKey, "s", t)))
        val (toReceiver, toCaller) = LinkKeys.sessionKeys(shared, pairingKey, t)
        link.channel = SealedChannel(sendKey = toCaller, receiveKey = toReceiver)
        link.timeout(20_000)
        when (val cmd = link.read()) {
            is HMsg.SignIn -> when (val r = store.signInFromTagged(cmd.values)) {
                is SignInResult.Done -> {
                    link.send(HMsg.Ok)
                    _note.value = ConnectNote.SignedIn(them, r.account)
                    onSignedIn(r.account)
                }
                is SignInResult.Refused -> {
                    link.send(HMsg.Denied(r.reason))
                    _note.value = ConnectNote.Refused(them, r.reason)
                }
            }
            // Pairing only (the phone then sends its sign-in on a connection of its own).
            HMsg.Ok -> _note.value = ConnectNote.Paired(them)
            null -> Unit
            else -> link.send(HMsg.Denied(SignInStrings.ONLY_SIGN_IN))
        }
    }

    /** The challenge as the phone's [HMsg.Challenge] (never a TV) plus this computer's kind. */
    private fun challengeLine(me: String, nonce: String, myKey: String): String {
        val base = HWire.json.encodeToJsonElement(HMsg.serializer(), HMsg.Challenge(name, me, nonce, myKey, tv = false)).jsonObject
        return HWire.json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.JsonObject(base + ("kind" to JsonPrimitive(KIND))))
    }

    /** The receiving half of the code's twenty rounds (HandoffPeer.confirmCode with caller = false). */
    private fun confirmCode(link: HLink, code: String, own: ByteArray, other: ByteArray): Boolean {
        for (round in 0 until Passkey.ROUNDS) {
            val bit = Passkey.bit(code, round)
            val n = LinkKeys.nonce()
            val myCommit = Passkey.commit(n, "s", own, other, bit)
            val theirCommit = (link.read() as? HMsg.Commit)?.c ?: return false
            link.send(HMsg.Commit(myCommit))
            val revealed = (link.read() as? HMsg.Reveal)?.n?.let(LinkKeys::unhex) ?: return false
            if (!Passkey.opens(theirCommit, revealed, "c", other, own, bit)) return false
            link.send(HMsg.Reveal(LinkKeys.hex(n)))
        }
        return true
    }

    /** As the phone: 5 tries at a code a minute from one address, 20 from all. Counts the try. */
    private fun pairAllowed(from: String): Boolean = synchronized(pairAsks) {
        val now = clock()
        val it = pairAsks.values.iterator()
        while (it.hasNext()) {
            val q = it.next()
            while (q.isNotEmpty() && q.first < now - 60_000) q.removeFirst()
            if (q.isEmpty()) it.remove()
        }
        val mine = pairAsks[from]
        if ((mine?.size ?: 0) >= HandoffPeer.PAIR_ASKS_PER_MINUTE || pairAsks.values.sumOf { it.size } >= HandoffPeer.PAIR_ASKS_PER_MINUTE_ALL) return false
        pairAsks.getOrPut(from) { java.util.ArrayDeque() }.addLast(now)
        true
    }

    /**
     * The link a phone opens (its camera, from the QR code) to pair with this computer and then offer its sign-in:
     * the phone's own pairing link (Handoff.pairingLink): address, port, name, code and `s=1`. Spaces are %20, as the
     * phone's Uri reads them. Null when not listening or no code is open.
     */
    fun pairingLink(host: String): String? {
        val p = port ?: return null
        val c = code.value.value ?: return null
        return "prism://pair?h=${enc(host)}&p=$p&n=${enc(name)}&c=$c&s=1"
    }

    companion object {
        /** What this side says it is in its challenge. */
        const val KIND = "computer"
        private const val MAX_LINKS = 6
        private const val MAX_LINKS_PER_ADDRESS = 3

        fun defaultName(): String {
            val pc = System.getenv("COMPUTERNAME")?.trim()?.takeIf { it.isNotEmpty() }
                ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            return if (pc != null) "Prism on $pc" else "Prism on this computer"
        }

        /**
         * Everything both sides said, which every key and proof is bound to: the phone's transcript (HandoffPeer), and
         * when both sides said their kind, the kinds too (proposed for the phone in the same form, so only peers that
         * know kinds use it and older ones keep theirs).
         */
        internal fun transcript(
            callerDevice: String, receiverDevice: String, callerKey: String, receiverKey: String, callerNonce: String,
            receiverNonce: String, callerTv: Boolean, receiverTv: Boolean, callerKind: String, receiverKind: String,
        ): String {
            val base = "v${Handoff.VERSION}|$callerDevice|$receiverDevice|$callerKey|$receiverKey|$callerNonce|$receiverNonce|" +
                "${if (callerTv) 1 else 0}${if (receiverTv) 1 else 0}"
            return if (callerKind.isNotEmpty() && receiverKind.isNotEmpty()) "$base|k:$callerKind,$receiverKind" else base
        }

        /** The kind a hello says (lower-case letters only), or "" for none. */
        internal fun kindOf(line: String): String = runCatching {
            HWire.json.parseToJsonElement(line).jsonObject["kind"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.trim()?.lowercase()?.takeIf { it.length in 1..20 && it.all { ch -> ch in 'a'..'z' } }.orEmpty()

        /** One line (without its newline) read a byte at a time, so nothing past it is taken; null at the end or if too long. */
        internal fun readRawLine(input: InputStream, max: Int): String? {
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (b == '\n'.code) return out.toString(Charsets.UTF_8.name())
                out.write(b)
                if (out.size() > max) return null
            }
        }

        private fun sendRaw(socket: Socket, line: String) {
            val out = socket.getOutputStream()
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }

        private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
    }
}

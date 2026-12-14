package com.prism.music

import android.content.Context
import androidx.room.Room
import com.prism.music.data.PrismLibrary
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.toEntity
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.LookKinds
import com.prism.music.sync.PhoneSync
import com.prism.music.sync.SyncKinds
import com.prism.music.sync.SyncTransport
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncPeer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Phone/desktop sync on the phone's own stores (PhoneSync): two phones' worth of stores in one test (each its own library,
 * prefs files, database and lyrics; the settings store is the process's one, so only the phone's side is read for it).
 * Every kind goes across and back, the play and history hooks record, and the per-device settings never go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class PhoneSyncTest {
    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings by lazy { SettingsRepository(app, scope) }
    private val dbs = ArrayList<PrismDatabase>()

    @After fun end() {
        scope.cancel()
        dbs.forEach { it.close() }
    }

    private val phonePeer = SyncPeer("phone", "Made-up Phone")
    private val otherPeer = SyncPeer("other", "Made-up Tablet")

    private fun song(id: String) = Song(id, "Made-up $id", listOf(ArtistRef("Made-up Artist", "UCmadeup")), durationSec = 200)

    inner class Device(val name: String, val me: SyncPeer, other: SyncPeer) {
        val dir = File(app.filesDir, "dev-$name").apply { deleteRecursively(); mkdirs() }
        val library = PrismLibrary(File(dir, "library"))
        val prefs = { n: String -> app.getSharedPreferences("$name-$n", Context.MODE_PRIVATE) }
        val db: PrismDatabase = Room.inMemoryDatabaseBuilder(app, PrismDatabase::class.java).allowMainThreadQueries().build().also { dbs += it }
        val lyrics = UserLyricsStore(File(dir, "lyrics"))
        val pairings = MemorySyncPairings().apply { pair(other.id, "made-up-key"); mark(other) }
        val sync = PhoneSync(dir, PhoneSync.Parts(library, settings, prefs, db, null, { null }, { lyrics }), pairings, scope, debounceMs = 100, log = {})
        val runner get() = sync.runner
    }

    private fun pair(a: Device, b: Device) {
        a.runner.transport = SyncTransport { _, bytes -> b.runner.serve(a.me, bytes) }
        b.runner.transport = SyncTransport { _, bytes -> a.runner.serve(b.me, bytes) }
    }

    private fun devices(): Pair<Device, Device> {
        val phone = Device("phone", phonePeer, otherPeer)
        val other = Device("other", otherPeer, phonePeer)
        pair(phone, other)
        return phone to other
    }

    @Test
    fun everyPhoneKindGoesAcrossAndBack() = runBlocking {
        val (phone, other) = devices()
        val list = phone.library.create("Made-up road trip", listOf(song("vid_aaaaaa1"), song("vid_bbbbbb2")))
        phone.prefs(PhoneSync.BEST_PARTS).edit().putLong("vid_aaaaaa1", 42_000).commit()
        phone.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", -300).commit()
        phone.prefs(PhoneSync.DISLIKES).edit().putStringSet("ids", setOf("vid_cccccc3")).commit()
        phone.lyrics.put("vid_aaaaaa1", "[00:01.00]A made-up line")
        phone.db.songs().upsert(song("vid_aaaaaa1").toEntity())
        val play = PlayEventEntity(songId = "vid_aaaaaa1", timestamp = 1_700_000_000_000, playedMs = 90_000)
        phone.db.plays().insert(play)

        assertEquals(1, phone.runner.runFirstSync(otherPeer).let { if (it) 1 else 0 })
        assertEquals(listOf("vid_aaaaaa1", "vid_bbbbbb2"), other.library.list(list)!!.songs.map { it.id })
        assertEquals(42_000L, other.prefs(PhoneSync.BEST_PARTS).getLong("vid_aaaaaa1", -1))
        assertEquals(-300L, other.prefs(PhoneSync.LYRIC_OFFSETS).getLong("vid_aaaaaa1", 0))
        assertEquals(setOf("vid_cccccc3"), other.prefs(PhoneSync.DISLIKES).getStringSet("ids", null))
        assertEquals("[00:01.00]A made-up line", other.lyrics.get("vid_aaaaaa1"))
        assertEquals(1, other.db.plays().events(0, Long.MAX_VALUE).size)

        // Back the other way, and a removal.
        other.library.add(list, listOf(song("vid_dddddd4")))
        other.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", 250).commit()
        assertEquals(1, other.runner.syncAll())
        assertEquals(listOf("vid_aaaaaa1", "vid_bbbbbb2", "vid_dddddd4"), phone.library.list(list)!!.songs.map { it.id })
        assertEquals(250L, phone.prefs(PhoneSync.LYRIC_OFFSETS).getLong("vid_aaaaaa1", 0))
        phone.library.delete(list)
        assertEquals(1, phone.runner.syncAll())
        assertNull(other.library.list(list))
    }

    @Test
    fun playsAndRemovalsFromTheHooksGoAcrossWithoutDoubles() = runBlocking {
        val (phone, other) = devices()
        phone.runner.runFirstSync(otherPeer)
        val e = PlayEventEntity(songId = "vid_eeeeee5", timestamp = 1_700_000_100_000, playedMs = 120_000)
        phone.db.songs().upsert(song("vid_eeeeee5").toEntity())
        phone.db.plays().insert(e)
        phone.sync.recordPlay(e, phone.db.songs().get("vid_eeeeee5"))
        phone.runner.syncAll()
        phone.runner.syncAll()
        other.runner.syncAll()
        assertEquals(1, other.db.plays().events(0, Long.MAX_VALUE).count { it.songId == "vid_eeeeee5" })
        assertTrue("the song came with its play", other.db.songs().get("vid_eeeeee5") != null)
        // "Remove from history" on the phone: gone on the other too.
        val stored = phone.db.plays().events(0, Long.MAX_VALUE).filter { it.songId == "vid_eeeeee5" }
        phone.sync.playsRemoved(stored)
        phone.runner.syncAll()
        assertEquals(0, other.db.plays().events(0, Long.MAX_VALUE).count { it.songId == "vid_eeeeee5" })
    }

    @Test
    fun perDeviceSettingsAndLibraryLayoutNeverLeaveAndTheSwitchGatesLooks() = runBlocking {
        val (phone, _) = devices()
        settings.editNow { }
        settings.setSyncLookSettings(true)
        settings.editNow { }
        val engine = phone.runner.engine()!!
        engine.scan()
        val sent = engine.store.live(SyncKinds.SETTING).keys
        // Nothing per device goes, the switch itself included, nor the library's layout (decision 6).
        for (name in LookKinds.PER_DEVICE) assertFalse(name, name in sent)
        assertFalse("sync_look_settings" in sent)
        assertFalse("library_view" in sent)
        assertTrue(sent.all { it in LookKinds.SYNCED })
        // Switched off, the Looks and settings kinds read nothing at all (never "all deleted").
        settings.setSyncLookSettings(false)
        settings.editNow { }
        val gated = phone.sync.kinds.first { it.name == SyncKinds.SETTING } as com.prism.music.sync.RegisterKind
        assertNull(gated.rows())
        settings.setSyncLookSettings(true)
        settings.editNow { }
    }

    @Test
    fun localFilesNeverLeaveAndAnEmptyBatchWipesNothing() = runBlocking {
        val (phone, other) = devices()
        val list = phone.library.create("Made-up mixed", listOf(song("vid_ffffff6"), Song("local:42", "My own file")))
        phone.runner.runFirstSync(otherPeer)
        assertEquals(listOf("vid_ffffff6"), other.library.list(list)!!.songs.map { it.id })
        // The phone keeps its own file where it was.
        assertEquals(listOf("vid_ffffff6", "local:42"), phone.library.list(list)!!.songs.map { it.id })
        // An empty batch for every kind changes nothing.
        for (k in phone.sync.kinds) when (k) {
            is com.prism.music.sync.RegisterKind -> k.applyIncoming(emptyMap())
            is com.prism.music.sync.ListKind -> k.applyIncoming(emptyMap())
        }
        assertEquals(listOf("vid_ffffff6", "local:42"), phone.library.list(list)!!.songs.map { it.id })
    }
}

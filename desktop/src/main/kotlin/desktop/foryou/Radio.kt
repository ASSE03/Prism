package desktop.foryou

import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.GenreSource
import com.prism.music.data.foryou.LocalRadio
import com.prism.music.data.foryou.MadeForYou
import com.prism.music.data.foryou.RadioTopUp
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.foryou.Variety
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.NextResult
import com.prism.music.data.model.Song
import com.prism.music.download.PlayLikelihood
import desktop.data.DesktopDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.time.LocalDate

/** YouTube Music's radio of a song or a mix: one page of it, and a token for the next. */
fun interface RadioSource {
    suspend fun radio(videoId: String?, playlistId: String?, continuation: String?, keepFirst: Boolean): NextResult
}

/**
 * The phone's AppContainer.radio: YouTube's answer, songs rather than their videos ("Radio: songs only", on by default
 * there), and disliked songs left out (I38); the first song stays when the listener asked for it ([keepFirst]).
 */
class YouTubeRadio(
    private val ytm: YouTubeMusic,
    private val songsOnly: () -> Boolean = { true },
    private val disliked: () -> Set<String> = { emptySet() },
) : RadioSource {
    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?, keepFirst: Boolean): NextResult {
        val r = withContext(Dispatchers.IO) { ytm.next(videoId, playlistId, null, continuation) }
        val base = if (songsOnly()) r.songsOnly(keepFirst) else r
        return base.copy(songs = MadeForYou.filterRadio(base.songs, disliked(), keepFirst))
    }
}

/**
 * Prism's own radio from this computer's music (the phone's YourMusic.radio): songs played around the seeds, by their
 * artists or in their genres, from a year of plays and the likes, nothing played in the last two hours. Read again
 * every few minutes at most.
 */
class OwnRadio(
    private val database: DesktopDatabase,
    private val recFeedback: RecFeedback,
    private val exclusions: Exclusions,
    private val disliked: () -> Set<String> = { emptySet() },
    private val genres: GenreSource = GenreSource.None,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Snapshot(
        val at: Long,
        val events: List<PlayEventEntity>,
        val songs: Map<String, Song>,
        val genres: Map<String, String>,
        val model: PlayLikelihood,
        val coListen: Map<String, Map<String, Double>>,
    ) {
        val lately: Map<String, Int> = events.filter { at - it.timestamp < Variety.LATELY_DAYS * DAY }.groupingBy { it.songId }.eachCount()
        val last: Map<String, Long> = HashMap<String, Long>().also { m -> events.forEach { e -> if (e.timestamp > (m[e.songId] ?: 0L)) m[e.songId] = e.timestamp } }
    }

    @Volatile private var snap: Snapshot? = null

    /** Forgets what was read (a phone's library came in): the next radio reads the new history. */
    fun forget() { snap = null }

    private fun ok(s: Song, dislikes: Set<String>) =
        !s.isEpisode && !s.isLive && s.id !in dislikes && !exclusions.blocks(s) && !exclusions.isSongExcluded(s.id)

    private suspend fun snapshot(): Snapshot {
        val now = now()
        snap?.takeIf { now - it.at < 5 * 60_000 }?.let { return it }
        return withContext(Dispatchers.IO) {
            val (events, liked, songs) = database.read { db ->
                val events = db.plays().tasteEventsSince(now - YEAR)
                val liked = db.songs().liked().map { it.toSong() }
                val songs = HashMap<String, Song>()
                events.map { it.songId }.distinct().chunked(500).flatMap { db.songs().getAll(it) }.forEach { songs[it.id] = it.toSong() }
                Triple(events, liked, songs)
            }
            liked.forEach { songs.putIfAbsent(it.id, it) }
            val dislikes = disliked()
            val g = runCatching { genres.cachedGenres(songs.values.filter { ok(it, dislikes) }) }.getOrDefault(emptyMap())
            val model = PlayLikelihood(events, songs, liked.map { it.id }.toSet(), now)
            val co = LocalRadio.coListen(events.map { LocalRadio.Play(it.songId, it.timestamp) })
            Snapshot(now, events, songs, g, model, co).also { snap = it }
        }
    }

    /** Up to [count] of your songs to follow [seedIds] (the newest last), none of [inQueue]. */
    suspend fun picks(seedIds: List<String>, inQueue: Set<String>, count: Int): List<LocalRadio.Pick> {
        val s = snapshot()
        val seeds = seedIds.mapNotNull { id -> s.songs[id] ?: withContext(Dispatchers.IO) { database.read { it.songs().get(id) } }?.toSong() }
        if (seeds.isEmpty()) return emptyList()
        val now = now()
        val dislikes = disliked()
        val recent = s.events.filter { now - it.timestamp < 2 * HOUR }.map { it.songId }.toSet()
        val seedGenres = seeds.filter { it.id !in s.genres }.takeIf { it.isNotEmpty() }
            ?.let { runCatching { genres.cachedGenres(it) }.getOrNull() }.orEmpty()
        val pool = LocalRadio.Pool(
            // Not clips under a minute (an album's intro, a skit): they'd break the run of songs.
            songs = s.songs.values.filter { ok(it, dislikes) && !it.isVideo && (it.durationSec == 0 || it.durationSec >= 60) },
            coListen = s.coListen,
            affinity = { song ->
                s.model.score(song) * Variety.rest(s.lately[song.id] ?: 0, s.last[song.id]?.let { (now - it) / 3_600_000.0 }, recFeedback.servedDaysAgo(song.id))
            },
            genreOf = { s.genres[it] ?: seedGenres[it] },
        )
        val day = LocalDate.now().toString()
        return LocalRadio.pick(seeds, pool, inQueue + recent, count) { id -> 0.9 + 0.2 * (((id + day + seedIds.last()).hashCode().toLong() and 0xffff) / 65535.0) }
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
        const val YEAR = 365 * DAY
    }
}

/**
 * What goes on the end of the queue when it nears its end (the phone's PlaybackService.maybeAutoplay, with its default
 * settings: "Autoplay from" both, no repeats off, the radio untuned): YouTube's radio of the seed leads, your own songs
 * that belong with it in between ([LocalRadio.besideYouTube]), [RadioTopUp]'s rests and refusals. A song's radio is
 * YouTube's alone.
 */
class RadioFeeder(
    private val radio: RadioSource,
    private val own: OwnRadio?,
    private val database: DesktopDatabase?,
    private val recFeedback: RecFeedback,
    private val exclusions: Exclusions,
    private val disliked: () -> Set<String> = { emptySet() },
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The songs to add after [queue], from [seed]'s radio (at [continuation]); null when YouTube and your music had nothing. */
    suspend fun more(queue: List<Song>, seed: String, continuation: String?, songRadio: Boolean): RadioTopUp.Answer? {
        val existing = queue.map { it.id }.toSet()
        val seeds = queue.takeLast(3).map { it.id }.filter { it.isNotBlank() }
        val ownRadio = own
        val ownPicks = if (songRadio || ownRadio == null) emptyList() else runCatching { ownRadio.picks(seeds, existing, 15) }
            .onFailure { rethrowCancel(it); System.err.println("radio: Prism's own radio failed: $it") }.getOrDefault(emptyList())
        val r = runCatching { radio.radio(seed, "RDAMVM$seed", continuation, false) }
            .onFailure { rethrowCancel(it); System.err.println("radio: YouTube's radio failed: $it") }.getOrNull()
        val mine = LocalRadio.besideYouTube(ownPicks, onlyYours = false, radio = r?.songs.orEmpty()).map { it.song }
        if (r == null && mine.isEmpty()) return null
        val heardLately = runCatching {
            withContext(Dispatchers.IO) { database?.read { it.plays().eventsSince(now() - RADIO_REST_MS).map { e -> e.songId }.toSet() } }
        }.onFailure(::rethrowCancel).getOrNull().orEmpty()
        val dislikes = disliked()
        val rules = RadioTopUp.Rules(
            existing, heardLately, turnedDown = { recFeedback.turnedDown(it.id, known = false) },
            allowed = { it.id !in dislikes && !exclusions.blocks(it) },
        )
        val first = r?.let { RadioTopUp.Page(it.songs, it.continuation) }
        val answer = RadioTopUp.next(first, seed, continuation, mine, songRadio, rules, shuffle = seed.hashCode().toLong() + queue.size)
        if (answer.add.isNotEmpty()) recFeedback.served(answer.add.map { it.id })
        return answer
    }

    private companion object {
        /** A look that was stopped (a newer queue, Prism quitting) stops here: it isn't a failure to carry on from. */
        fun rethrowCancel(e: Throwable) { if (e is CancellationException) throw e }

        /** The phone's RADIO_REST_MS: songs heard in the last four hours stay out of a top-up. */
        const val RADIO_REST_MS = 4 * 3_600_000L
    }
}

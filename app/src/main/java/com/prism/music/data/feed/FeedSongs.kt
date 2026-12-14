package com.prism.music.data.feed

import android.util.Log
import com.prism.music.AppContainer
import com.prism.music.data.foryou.Discover
import com.prism.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The swipe feed's songs, from what Prism already makes: New to you ([Discover]) when it's on Home, the songs new to the
 * listener in the Daily Mixes and the time-of-day mix, and YouTube Music's radios of a few of the listener's liked songs
 * (or, with no likes, songs they played). Nothing new is asked of any service beyond those radios. [FeedPicks] keeps
 * out what they've heard or keep, what they turned down, and explicit songs when the filter says so.
 */
class FeedSongs(private val c: AppContainer) {
    private val seedsUsed = HashSet<String>()
    private var mixesGiven = false

    /** Up to [limit] more cards, none of [seen] (keys, [FeedPicks.key]). Empty when nothing more can be found. */
    suspend fun more(seen: Set<String>, limit: Int = BATCH): List<Song> = withContext(Dispatchers.IO) {
        val rules = rules()
        val sources = ArrayList<List<Song>>()
        if (!mixesGiven) {
            mixesGiven = true
            runCatching { c.forYou.mix(Discover.NEW)?.songs }.getOrNull()?.let { sources += it.shuffled() }
            val mixes = c.forYou.mixes.value.orEmpty()
            // A mix's known songs are left out by the rules; what's left are the new ones it found.
            sources += mixes.flatMap { it.songs }.shuffled()
        }
        val seeds = seeds()
        if (seeds.isNotEmpty()) {
            val radios = coroutineScope {
                seeds.map { seed ->
                    async {
                        withTimeoutOrNull(RADIO_WAIT_MS) { runCatching { c.radio(seed.id, "RDAMVM${seed.id}").songs }.getOrNull() }.orEmpty()
                            .filter { it.id != seed.id }
                    }
                }.awaitAll()
            }
            // The radios first: they change from batch to batch, the mixes don't.
            sources.addAll(0, radios)
        }
        FeedPicks.pick(sources, rules, seen, limit).also {
            Log.i(TAG, "${it.size} cards from ${sources.size} sources (${seeds.size} radios)")
        }
    }

    /** A few seeds not used yet: liked songs drawn at random, else songs the listener played. */
    private suspend fun seeds(): List<Song> {
        val liked = runCatching { c.db.songs().liked().map { it.toSong() } }.getOrDefault(emptyList())
        val pool = liked.ifEmpty {
            val ids = runCatching { c.db.discover().heardSongs().map { it.id } }.getOrDefault(emptyList()).take(HEARD_SEEDS)
            runCatching { ids.chunked(500).flatMap { c.db.songs().getAll(it) }.map { it.toSong() } }.getOrDefault(emptyList())
        }
        return pool.filter { !it.isLocal && !it.isEpisode && !it.isLive && !it.isUpload && it.id !in seedsUsed }
            .shuffled().distinctBy { it.primaryArtist.lowercase() }.take(SEEDS_A_BATCH)
            .also { list -> seedsUsed += list.map { it.id } }
    }

    private suspend fun rules(): FeedPicks.Rules {
        val heard = c.discover.heard()
        val fb = c.recFeedback
        return FeedPicks.Rules(
            heard = heard::has,
            refused = { s ->
                c.library.isDisliked(s.id) || c.library.isLiked(s.id) || c.exclusions.blocks(s) || c.exclusions.isSongExcluded(s.id) ||
                    fb.turnedDown(s.id, known = false)
            },
            explicit = c.settings.current.behavior.explicitContent,
        )
    }

    companion object {
        private const val TAG = "PrismFeed"
        const val BATCH = 12
        private const val SEEDS_A_BATCH = 3
        private const val HEARD_SEEDS = 200
        private const val RADIO_WAIT_MS = 12_000L
    }
}

package desktop.ui.screens

import com.prism.music.R
import com.prism.music.data.foryou.LocalRadio
import com.prism.music.data.foryou.OnThisDay
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.seasonal.HolidayMixes
import com.prism.music.tr
import desktop.data.MusicSource
import desktop.data.Played
import desktop.ui.state.Route
import java.time.LocalDate
import java.time.ZoneId

/**
 * Home's lists made from this computer's own plays, by the phone's rules (data/foryou/YourMusic.sections): On repeat
 * (this month's most played, twice or more), Repeat rewind (played three times or more in the year before the last two
 * months, not since) and Forgotten favorites (likes not played in three months, and songs played five times or more not
 * in four). Each needs [MIN_LIST] songs to show, as on the phone; videos, episodes and live streams stay out.
 */
object YourLists {
    data class Lists(val onRepeat: List<Song>, val repeatRewind: List<Song>, val forgotten: List<Song>)

    const val MIN_LIST = 4
    private const val DAY = 86_400_000L
    private const val YEAR = 365 * DAY

    fun of(plays: List<Played>, liked: List<Song>, now: Long = System.currentTimeMillis()): Lists {
        val ok: (Song) -> Boolean = { !it.isEpisode && !it.isLive && !it.isVideo }
        val songs = HashMap<String, Song>()
        plays.forEach { songs.putIfAbsent(it.song.id, it.song) }
        liked.forEach { songs.putIfAbsent(it.id, it) }
        val byId = plays.groupBy { it.song.id }
        val last = byId.mapValues { (_, p) -> p.maxOf { it.at } }
        fun counted(from: Long, to: Long) = plays.asSequence().filter { it.at in from until to }.groupingBy { it.song.id }.eachCount()
        fun finish(list: List<Song>) = list.filter(ok).distinctBy { LocalRadio.sameSong(it) }.take(30).takeIf { it.size >= MIN_LIST }.orEmpty()

        val month = counted(now - 30 * DAY, now)
        val onRepeat = finish(
            month.filter { it.value >= 2 }.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { last[it.key] ?: 0 })
                .mapNotNull { songs[it.key] },
        )
        val before = counted(now - YEAR, now - 60 * DAY)
        val repeatRewind = finish(
            before.filter { it.value >= 3 && (last[it.key] ?: 0) < now - 60 * DAY }.entries.sortedByDescending { it.value }.mapNotNull { songs[it.key] },
        )
        val counts = byId.mapValues { it.value.size }
        val forgotten = finish(
            (liked.filter { (last[it.id] ?: 0) < now - 90 * DAY } +
                counts.filter { it.value >= 5 && (last[it.key] ?: 0) < now - 120 * DAY }.keys.mapNotNull { songs[it] })
                .distinctBy { it.id }.sortedByDescending { counts[it.id] ?: 0 },
        )
        return Lists(onRepeat, repeatRewind, forgotten)
    }

    /** On this day: what was played a year ago today, most heard first (the phone's Discover.onThisDay, from this computer's plays). */
    fun onThisDay(plays: List<Played>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<Song> {
        val day = OnThisDay.window(today, zone)
        return plays.filter { it.at in day }.groupBy { it.song.id }.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<Played>>> { it.value.size }.thenByDescending { e -> e.value.sumOf { it.ms } })
            .map { it.value.first().song }
            .filter { !it.isEpisode && !it.isLive }.distinctBy { LocalRadio.sameSong(it) }.take(OnThisDay.MAX_SONGS)
    }

    /** "Most played in [year]" (the phone's rule section): that year's 40 most played. */
    fun mostPlayedIn(plays: List<Played>, year: Int, zone: ZoneId = ZoneId.systemDefault()): List<Song> {
        val from = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        return plays.filter { it.at in from until to }.groupBy { it.song.id }.entries
            .sortedByDescending { it.value.size }.map { it.value.first().song }.take(40)
    }
}

/**
 * Home sections of the listener's own making (the phone's OwnSections, 1.7.6): an album, playlist, artist, mix or
 * holiday mix pinned to Home ("pin:album:<id>"), and the rule sections ("rule:liked_month", "rule:year:2025").
 * "Downloads you haven't played" waits for downloads on the desktop.
 */
object OwnSections {
    data class Pin(val kind: String, val id: String)

    fun isOwn(key: String) = key.startsWith(HomeSections.PIN_PREFIX) || key.startsWith("rule:")

    fun pinOf(key: String): Pin? {
        if (!key.startsWith(HomeSections.PIN_PREFIX)) return null
        val parts = key.removePrefix(HomeSections.PIN_PREFIX).split(':', limit = 2)
        return if (parts.size == 2 && parts[1].isNotBlank()) Pin(parts[0], parts[1]) else null
    }

    /** Where a pin's section opens: its own page (a mix the phone plays as a radio has none). */
    fun pageOf(key: String, title: String = ""): Route? {
        val p = pinOf(key) ?: return null
        return when (p.kind) {
            "album" -> Route.Album(p.id, title)
            "playlist" -> Route.PlaylistPage(p.id, title)
            "artist" -> Route.Artist(p.id, title)
            HomeSections.HOLIDAY_PIN -> Route.Mix(HolidayMixes.PREFIX + p.id, title)
            else -> null
        }
    }

    /** Pins that can show as one tile: those with a page of their own to open. */
    fun canTile(key: String) = pageOf(key) != null

    /** What a tile says under its name. */
    fun kindOf(key: String): String? = when (pinOf(key)?.kind) {
        "album" -> tr(R.string.album)
        "playlist", HomeSections.HOLIDAY_PIN -> tr(R.string.playlist)
        "artist" -> tr(R.string.artist)
        else -> null
    }

    /** What a rule or pin section says about itself under its name. */
    fun strapline(key: String): String? = when {
        key == HomeSections.LIKED_MONTH -> tr(R.string.your_likes_from_the_last_30)
        key.startsWith(HomeSections.YEAR_PREFIX) -> tr(R.string.your_most_played_that_year)
        key.startsWith(HomeSections.PIN_PREFIX) -> tr(R.string.pinned)
        else -> null
    }

    /** Whether the desktop can fill [key] (downloads and unknown rules can't). */
    fun shows(key: String): Boolean = when {
        key == HomeSections.LIKED_MONTH -> true
        key.startsWith(HomeSections.YEAR_PREFIX) -> key.removePrefix(HomeSections.YEAR_PREFIX).toIntOrNull() != null
        else -> pinOf(key)?.kind in setOf("album", "playlist", "artist", "mix", HomeSections.HOLIDAY_PIN)
    }

    /** Where a section's songs come from. */
    class Sources(
        val music: MusicSource,
        val plays: suspend () -> List<Played>,
        val likedSince: suspend (Long) -> List<Song>,
        val holidayMix: suspend (String) -> List<Song>,
        val now: () -> Long = System::currentTimeMillis,
    )

    /** [key]'s songs (50 at most): nothing when they can't be loaded. */
    suspend fun songs(key: String, from: Sources): List<Song> = runCatching {
        when {
            key == HomeSections.LIKED_MONTH -> from.likedSince(from.now() - 30L * 86_400_000L).take(40)
            key.startsWith(HomeSections.YEAR_PREFIX) ->
                key.removePrefix(HomeSections.YEAR_PREFIX).toIntOrNull()?.let { YourLists.mostPlayedIn(from.plays(), it) }.orEmpty()
            else -> {
                val p = pinOf(key) ?: return@runCatching emptyList()
                when (p.kind) {
                    "album" -> from.music.album(p.id).songs
                    "playlist", "mix" -> from.music.playlist(p.id).songs
                    "artist" -> from.music.artist(p.id).shelves.firstOrNull { s -> s.items.any { it is SongItem } }
                        ?.items?.filterIsInstance<SongItem>()?.map { it.song }.orEmpty()
                    HomeSections.HOLIDAY_PIN -> from.holidayMix(HolidayMixes.PREFIX + p.id)
                    else -> emptyList()
                }.take(50)
            }
        }
    }.getOrDefault(emptyList())
}

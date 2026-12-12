package com.prism.music.data.db

/**
 * Desktop stand-in for the phone's CountedPlayDao (Prism's plays together with imported histories, "Count history from",
 * 1.8.1). The desktop doesn't bring other apps' histories in yet, so nothing implements it: the shared PlayStats.kt names
 * it, and the desktop counts its own plays only (com.prism.music.data.imports.PrismPlays). When imports come to the
 * desktop, this becomes the phone's Room DAO.
 */
interface CountedPlayDao {
    suspend fun totalMs(o: List<String>, from: Long, to: Long): Long
    suspend fun count(o: List<String>, from: Long, to: Long): Int
    suspend fun topSongs(o: List<String>, from: Long, to: Long, limit: Int): List<SongPlays>
    suspend fun topArtists(o: List<String>, from: Long, to: Long, limit: Int): List<ArtistPlays>
    suspend fun monthly(o: List<String>, from: Long, to: Long): List<MonthTotal>
    suspend fun clockHours(q: androidx.sqlite.db.SupportSQLiteQuery): List<HourTotal>
    suspend fun clockDays(q: androidx.sqlite.db.SupportSQLiteQuery): List<DayTotal>
    suspend fun clockSongs(q: androidx.sqlite.db.SupportSQLiteQuery): List<SongPlays>
    suspend fun activeDays(o: List<String>, from: Long, to: Long): Int
    suspend fun firstEvent(o: List<String>): Long?
    suspend fun events(o: List<String>, from: Long, to: Long): List<PlayEventEntity>
    suspend fun songCount(o: List<String>, from: Long, to: Long): Int
    suspend fun playsOf(o: List<String>, songId: String, to: Long): Int
    suspend fun artistCount(o: List<String>, from: Long, to: Long): Int
    suspend fun newArtists(o: List<String>, from: Long, to: Long): List<ArtistPlays>
    suspend fun topAlbums(o: List<String>, from: Long, to: Long, limit: Int): List<AlbumPlays>
    suspend fun firstPlay(o: List<String>, from: Long, to: Long): FirstPlay?
    suspend fun bySource(o: List<String>, from: Long, to: Long): List<SourcePlays>
    suspend fun tasteTopSongs(o: List<String>, from: Long, to: Long, limit: Int): List<SongPlays>
    suspend fun tasteTopArtists(o: List<String>, from: Long, to: Long, limit: Int): List<ArtistPlays>
    suspend fun tasteEventsSince(o: List<String>, since: Long): List<PlayEventEntity>
    suspend fun matchedCount(o: List<String>, from: Long, to: Long): Int
}

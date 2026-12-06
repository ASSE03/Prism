package com.prism.music.data.db

/** Desktop spike stand-ins for the lyric cache's Room rows (Room 2.7+ runs on the JVM too; see the plan). */
data class LyricsEntity(val songId: String, val source: String, val synced: Boolean, val content: String, val fetchedAt: Long)
data class LyricsStamp(val songId: String, val rowCount: Int, val latest: Long)

interface LyricsDao {
    suspend fun get(songId: String, source: String): LyricsEntity?
    suspend fun allFor(songId: String): List<LyricsEntity>
    suspend fun put(e: LyricsEntity)
}

/** Kept in memory for the spike. */
class MemoryLyricsDao : LyricsDao {
    private val rows = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, LyricsEntity>()
    override suspend fun get(songId: String, source: String) = rows[songId to source]
    override suspend fun allFor(songId: String) = rows.values.filter { it.songId == songId }
    override suspend fun put(e: LyricsEntity) { rows[e.songId to e.source] = e }
}

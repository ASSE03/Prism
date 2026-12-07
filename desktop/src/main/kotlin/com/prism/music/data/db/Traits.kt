package com.prism.music.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// The desktop's copy of the phone's Traits.kt table (see Database.kt); the DAO comes with the desktop's scans.

/** What's been measured of a song (1.8.3), in one place where it can be filtered: its tempo, key, loudness and energy. */
@Entity(tableName = "song_traits", indices = [Index("bpm"), Index("energy")])
data class SongTraitsEntity(
    @PrimaryKey val songId: String,
    /** Beats per minute; null with no beat found. */
    val bpm: Double?,
    /** The beat is clear enough to go by. */
    val bpmSure: Boolean,
    /** The key, encoded; null with no clear key. */
    val key: String?,
    /** The key on the Camelot wheel ("8A"), for filtering. */
    val camelot: String?,
    /** Integrated loudness, LUFS. */
    val lufs: Float?,
    /** 0 (calm) … 1 (energetic). */
    val energy: Float?,
    /** Measured over the whole song (true) or from DJ mode's three stretches of it (false; the whole song's wins). */
    val whole: Boolean,
    val measuredAt: Long,
)

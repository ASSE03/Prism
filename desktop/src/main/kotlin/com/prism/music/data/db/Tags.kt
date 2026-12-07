package com.prism.music.data.db

import androidx.room.Entity
import androidx.room.Index

// The desktop's copy of the phone's Tags.kt table (see Database.kt); the DAO comes with the desktop's tags.

/**
 * One of the listener's own labels on a song ("gym", "rainy day"; 1.8.3). A song can have many; a tag is its name, as
 * first typed. Kept on the device, in backups, never sent anywhere.
 */
@Entity(tableName = "song_tags", primaryKeys = ["tag", "songId"], indices = [Index("songId")])
data class SongTagEntity(
    val tag: String,
    val songId: String,
    val addedAt: Long,
)

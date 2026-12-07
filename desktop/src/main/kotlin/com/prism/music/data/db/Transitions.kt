package com.prism.music.data.db

import androidx.room.Entity
import kotlinx.serialization.Serializable

// The desktop's copy of the phone's Transitions.kt table (see Database.kt); the DAO comes with Mix it yourself.

/**
 * The listener's own transition between two songs of a playlist (1.8.8, "Mix it yourself"): kept with the playlist,
 * for [fromId] running into [toId] in that order. [usedAt]: when it last played (0: never), for the yearly prune.
 */
@Serializable
@Entity(tableName = "transitions", primaryKeys = ["playlistId", "fromId", "toId"])
data class TransitionEntity(
    val playlistId: String,
    val fromId: String,
    val toId: String,
    val outMs: Long,
    val inMs: Long,
    val lengthMs: Long,
    val style: String,
    val snap: Boolean,
    val changedAt: Long,
    val usedAt: Long = 0,
)

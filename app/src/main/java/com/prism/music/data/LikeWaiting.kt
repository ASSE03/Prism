package com.prism.music.data

import kotlinx.serialization.Serializable

/**
 * L1 (1.8.8.5, #609): a like or unlike sent to YouTube Music that no sync has seen land yet. Prism keeps it as it is
 * here ([liked]) meanwhile: a sync doesn't take a waiting like away (a like that never reached the account used to be
 * dropped at the next sync, so likes made in Prism vanished), and doesn't bring a waiting unlike back.
 */
@Serializable
data class WaitingLike(val liked: Boolean, val at: Long, val tries: Int = 1, val told: Boolean = false)

object LikeWaiting {
    /** Sends before Prism stops sending one again and says so (once). */
    const val MAX_TRIES = 3

    /**
     * What a sync makes of the waiting likes, given the account's liked songs ([remote]):
     * - [still]: what keeps waiting (sent again: one more try; given up: kept here, [WaitingLike.told]);
     * - [resend]: sent again now, (id, liked);
     * - [givenUp]: reached [MAX_TRIES] with this sync and not told yet: the listener is told once.
     * One the account shows as Prism has it has landed and stops waiting.
     */
    data class Settle(val still: Map<String, WaitingLike>, val resend: List<Pair<String, Boolean>>, val givenUp: List<String>)

    fun settle(waiting: Map<String, WaitingLike>, remote: Set<String>): Settle {
        val still = LinkedHashMap<String, WaitingLike>()
        val resend = ArrayList<Pair<String, Boolean>>()
        val givenUp = ArrayList<String>()
        for ((id, w) in waiting) {
            if (w.liked == (id in remote)) continue // landed
            when {
                w.told -> still[id] = w
                w.tries >= MAX_TRIES -> { givenUp += id; still[id] = w.copy(told = true) }
                else -> { resend += id to w.liked; still[id] = w.copy(tries = w.tries + 1) }
            }
        }
        return Settle(still, resend, givenUp)
    }

    /** Likes a sync mustn't take away (still waiting to land, liked here). */
    fun keepLiked(waiting: Map<String, WaitingLike>): Set<String> = waiting.filterValues { it.liked }.keys

    /** Unlikes a sync mustn't bring back (still waiting to land, unliked here). */
    fun keepUnliked(waiting: Map<String, WaitingLike>): Set<String> = waiting.filterValues { !it.liked }.keys
}

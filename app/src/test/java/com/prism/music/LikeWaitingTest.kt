package com.prism.music

import com.prism.music.data.LibraryRepository
import com.prism.music.data.LikeWaiting
import com.prism.music.data.WaitingLike
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L1 (1.8.8.5, #609): likes made in Prism that YouTube Music hasn't shown yet aren't lost at the next sync. Today a like
 * that never reached the account is dropped by the sync after it (the reporter's 16 liked songs never grew).
 */
class LikeWaitingTest {
    private val now = 1_000_000L

    @Test fun aWaitingLikeIsNotTakenAwayBySync() {
        val before = setOf("liked-in-prism", "old")
        val remote = setOf("old")
        val waiting = mapOf("liked-in-prism" to WaitingLike(liked = true, at = now))
        val kept = LikeWaiting.keepLiked(waiting)
        assertEquals(emptyList<String>(), LibraryRepository.likesToDrop(before, remote, kept))
    }

    @Test fun aLikeTheAccountShowsHasLanded() {
        val s = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now), "b" to WaitingLike(false, now)), remote = setOf("a"))
        assertEquals("a liked song listed and an unliked one gone: both landed", emptyMap<String, WaitingLike>(), s.still)
        assertEquals(emptyList<Pair<String, Boolean>>(), s.resend)
    }

    @Test fun oneNotLandedIsSentAgainWithOneMoreTry() {
        val s = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now, tries = 1), "b" to WaitingLike(false, now, tries = 1)), remote = setOf("b"))
        assertEquals(listOf("a" to true, "b" to false), s.resend)
        assertEquals(2, s.still.getValue("a").tries)
        assertEquals(2, s.still.getValue("b").tries)
        assertEquals(emptyList<String>(), s.givenUp)
    }

    @Test fun afterThreeTriesPrismSaysSoOnceAndKeepsItHere() {
        val third = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now, tries = 3)), remote = emptySet())
        assertEquals("told once", listOf("a"), third.givenUp)
        assertEquals(emptyList<Pair<String, Boolean>>(), third.resend)
        assertTrue("still kept liked in Prism", third.still.getValue("a").told)
        assertEquals(setOf("a"), LikeWaiting.keepLiked(third.still))

        val after = LikeWaiting.settle(third.still, remote = emptySet())
        assertEquals("not told again", emptyList<String>(), after.givenUp)
        assertEquals("not sent again", emptyList<Pair<String, Boolean>>(), after.resend)
        assertEquals(setOf("a"), LikeWaiting.keepLiked(after.still))
    }

    @Test fun aGivenUpLikeThatLandsLaterStopsWaiting() {
        val s = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now, tries = 3, told = true)), remote = setOf("a"))
        assertEquals(emptyMap<String, WaitingLike>(), s.still)
    }

    @Test fun aWaitingUnlikeIsNotBroughtBack() {
        val waiting = mapOf("u" to WaitingLike(liked = false, at = now), "l" to WaitingLike(liked = true, at = now))
        assertEquals(setOf("u"), LikeWaiting.keepUnliked(waiting))
        assertEquals(setOf("l"), LikeWaiting.keepLiked(waiting))
    }
}

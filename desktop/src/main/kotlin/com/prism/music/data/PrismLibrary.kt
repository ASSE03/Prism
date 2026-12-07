package com.prism.music.data

/*
 * Desktop stand-in for the one part of the phone's PrismLibrary (data/PrismLibrary.kt) the shared mixing code reads:
 * which playlist ids are YouTube Music's mixes (MadeForYou.isMadeForYouPlaylist). The phone's whole file pulls in its
 * Smart playlists and their database, which aren't on the desktop yet; when Prism's own playlists come, the phone's
 * file replaces this one (copyShared) and this goes.
 */
class PrismLibrary private constructor() {
    companion object {
        /** The phone's rule, word for word: a radio or mix ("RD…"), not one of YouTube's curated lists ("RDCLAK…"). */
        fun isMix(id: String) = id.removePrefix("VL").let { it.startsWith("RD") && !it.startsWith("RDCLAK") }
    }
}

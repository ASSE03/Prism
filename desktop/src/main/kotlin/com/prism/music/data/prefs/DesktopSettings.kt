package com.prism.music.data.prefs

/**
 * Desktop spike stand-in for the settings the shared engine reads. On Android, AppSettings lives in Settings.kt with
 * DataStore keys, Compose types and translated labels in one 4,300-line file; a real :core splits the plain values out.
 */
enum class AudioQuality { HIGH, NORMAL, LOW }

enum class LyricsSource { APPLE, LYRICSPLUS, BINI, QQ, LRCLIB, NETEASE, KUGOU, UNISON, YTMUSIC, GENIUS, EMBEDDED, USER }

data class AppSettings(
    val cookie: String = "",
    val visitorData: String = "",
    val dataSyncId: String = "",
    val authUser: Int = 0,
    val preferSynced: Boolean = true,
    val behavior: BehaviorPrefs = BehaviorPrefs(),
    val audioQuality: AudioQuality = AudioQuality.HIGH,
    val cellularQuality: AudioQuality = AudioQuality.HIGH,
    val premiumStream: Boolean = false,
    val dataSaver: Boolean = false,
    val lossless: Boolean = true,
    val videoMaxHeight: Int = 1080,
    val contentCountry: String = "",
    val skipCensored: Boolean = true,
    /** Radio when the queue ends (the phone's Autoplay; on by default there, so here too). */
    val autoplay: Boolean = true,
    /** Radios play songs rather than their music videos (the phone's "Radio: songs only"; on by default there). */
    val radioSongsOnly: Boolean = true,
    val lyricsSources: List<LyricsSource> = listOf(
        LyricsSource.APPLE, LyricsSource.LYRICSPLUS, LyricsSource.BINI, LyricsSource.QQ, LyricsSource.LRCLIB,
        LyricsSource.NETEASE, LyricsSource.KUGOU, LyricsSource.UNISON, LyricsSource.YTMUSIC, LyricsSource.GENIUS,
    ),
) {
    val isLoggedIn: Boolean get() = cookie.contains("SAPISID")

    /** The sign-in's values (the cookie above all: a key to the whole Google account) never show; only their lengths. */
    override fun toString(): String =
        "AppSettings(cookie=<${cookie.length} chars>, visitorData=<${visitorData.length} chars>, " +
            "dataSyncId=<${dataSyncId.length} chars>, authUser=$authUser, preferSynced=$preferSynced, behavior=$behavior, " +
            "audioQuality=$audioQuality, cellularQuality=$cellularQuality, premiumStream=$premiumStream, " +
            "dataSaver=$dataSaver, lossless=$lossless, videoMaxHeight=$videoMaxHeight, contentCountry=$contentCountry, " +
            "skipCensored=$skipCensored, autoplay=$autoplay, radioSongsOnly=$radioSongsOnly, lyricsSources=$lyricsSources)"
}

class SettingsRepository(initial: AppSettings = AppSettings()) {
    @Volatile var current: AppSettings = initial
}

data class BehaviorPrefs(
    val embeddedLyrics: Boolean = false,
    /** History paused until this time (0: not paused); the phone's HistoryPause reads it. */
    val historyPausedUntil: Long = 0L,
    /** How long a song is heard before it counts as a play (the phone's PlayCount; 10 s by default). */
    val playCountSeconds: Int = 10,
    /** YouTube Music's history told only once a play counts (the phone's PlayCount.accountAfterMs). */
    val playCountOnAccount: Boolean = false,
)

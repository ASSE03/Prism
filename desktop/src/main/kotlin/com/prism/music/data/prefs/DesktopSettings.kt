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
    val lyricsSources: List<LyricsSource> = listOf(
        LyricsSource.APPLE, LyricsSource.LYRICSPLUS, LyricsSource.BINI, LyricsSource.QQ, LyricsSource.LRCLIB,
        LyricsSource.NETEASE, LyricsSource.KUGOU, LyricsSource.UNISON, LyricsSource.YTMUSIC, LyricsSource.GENIUS,
    ),
) {
    val isLoggedIn: Boolean get() = cookie.contains("SAPISID")
}

class SettingsRepository(initial: AppSettings = AppSettings()) {
    @Volatile var current: AppSettings = initial
}

data class BehaviorPrefs(val embeddedLyrics: Boolean = false)

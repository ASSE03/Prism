package desktop.ui.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.RomanizeMode
import com.prism.music.ui.player.LyricsPanel
import com.prism.music.ui.player.LyricsProviderSheet
import com.prism.music.ui.player.LyricsState
import com.prism.music.ui.player.romanizeMode
import com.prism.music.ui.theme.LocalContainer
import desktop.ui.theme.PrismDesktopTheme

internal sealed interface LyricsUiState {
    data object Loading : LyricsUiState
    data object Empty : LyricsUiState
    data class Ready(val lyrics: Lyrics) : LyricsUiState
}

/**
 * The playing song's lyrics, loaded once for the whole full player: the lyrics pane, the current line under the cover
 * and the full window view all read this one ([state] is the phone's LyricsState once they're found).
 */
class PlayerLyrics internal constructor(val song: Song?) {
    internal var ui by mutableStateOf<LyricsUiState>(if (song == null) LyricsUiState.Empty else LyricsUiState.Loading)
    /** The phone's lyrics state (null while loading or when there are none). */
    var state by mutableStateOf<LyricsState?>(null)
        internal set
    val lyrics: Lyrics? get() = (ui as? LyricsUiState.Ready)?.lyrics
}

/** Loads [song]'s lyrics through [lyricsLoader] off the UI thread (cancelled when the song changes). */
@Composable
fun rememberPlayerLyrics(song: Song?, lyricsLoader: LyricsLoader): PlayerLyrics {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val holder = remember(song?.id) { PlayerLyrics(song) }
    LaunchedEffect(song?.id, lyricsLoader) {
        if (song == null) { holder.ui = LyricsUiState.Empty; return@LaunchedEffect }
        holder.ui = LyricsUiState.Loading
        val loaded = lyricsLoader.load(song)
        if (loaded == null || loaded.lines.none { !it.isGap && it.text.isNotBlank() }) { holder.ui = LyricsUiState.Empty; return@LaunchedEffect }
        holder.state = LyricsState(container.lyrics, song, scope).apply { lyrics = loaded; source = loaded.source; loading = false }
        holder.ui = LyricsUiState.Ready(loaded)
    }
    return holder
}

/**
 * The lyrics in the full player: looked up off the UI thread through [lyricsLoader] (cancelled when the song changes),
 * then drawn by the phone's own renderer (the shared ui/player/PlayerLyrics.kt `LyricsPanel`, with LyricStyles.kt), so
 * Settings → Lyrics & Sing (style, colors, weight, size, spacing, focus blur, alignment, lines ahead, translation,
 * romanizing) draws here exactly as on the phone. Word-synced lines sweep word by word on the phone's lyric clock, which
 * only the sung line reads, so the other lines never redraw as the song plays; a click on a line seeks to it (through
 * the container's player, desktop.ui.shared.SharedDrawing). Needs [LocalContainer] (SharedDrawing provides it).
 *
 * As on a phone's wide player, the lyrics sit on the player's own background (no lyrics background of their own).
 */
@Composable
fun FullPlayerLyricsPane(
    song: Song?,
    playing: Boolean,
    lyricsLoader: LyricsLoader,
    modifier: Modifier = Modifier,
    /** Lyrics already being loaded for the player ([rememberPlayerLyrics]); null loads them here. */
    loaded: PlayerLyrics? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val container = LocalContainer.current

    val holder = loaded ?: rememberPlayerLyrics(song, lyricsLoader)
    val uiState = holder.ui

    Box(modifier = modifier.fillMaxSize()) {
        when (val current = uiState) {
            LyricsUiState.Loading -> Column(
                modifier = Modifier.align(Alignment.Center).testTag("lyrics_loading"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(color = colors.fullPlayerMuted, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                Text(text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_loading), style = MaterialTheme.typography.bodyMedium, color = colors.fullPlayerMuted)
            }

            LyricsUiState.Empty -> Box(modifier = Modifier.align(Alignment.Center).testTag("lyrics_empty"), contentAlignment = Alignment.Center) {
                Text(text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_none), style = MaterialTheme.typography.titleMedium, color = colors.fullPlayerMuted)
            }

            is LyricsUiState.Ready -> {
                val lyrics = current.lyrics
                val playingSong = song ?: return@Box
                val state = holder.state ?: return@Box
                var sourceSheet by remember(playingSong.id) { mutableStateOf(false) }
                val canRomanize = remember(lyrics) { DesktopRomanizer.canRomanize(lyrics.lines) }
                val mode = romanizeMode(playingSong.id)
                val overrides by container.romanizer.overrides.collectAsState()

                Column(Modifier.fillMaxSize()) {
                    LyricsPanel(
                        state = state,
                        isPlaying = playing,
                        controlsOpen = true,
                        onRevealControls = {},
                        onHideControls = {},
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag(if (lyrics.synced) "lyrics_synced" else "lyrics_plain"),
                        lyricsGround = false,
                        onChangeSource = { sourceSheet = true },
                    )
                    if (canRomanize) {
                        Spacer(Modifier.height(10.dp))
                        // The phone's per-song pick (its ⋯ menu): romanize this song or not, over Settings → Lyrics.
                        val on = mode != RomanizeMode.OFF
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            Box(
                                modifier = Modifier
                                    .clip(shapes.pill)
                                    .then(
                                        if (on) Modifier.background(colors.fullPlayerButtonBg)
                                        else Modifier.border(1.dp, colors.fullPlayerOnBg.copy(alpha = 0.25f), shapes.pill),
                                    )
                                    .clickable { container.romanizer.overrides.value = overrides + (playingSong.id to !on) }
                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                                    .testTag("lyrics_romanize_toggle"),
                            ) {
                                Text(
                                    text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_romanize),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (on) colors.fullPlayerButtonIcon else colors.fullPlayerOnBg.copy(alpha = 0.78f),
                                )
                            }
                        }
                    }
                }
                if (sourceSheet) LyricsProviderSheet(state) { sourceSheet = false }
            }
        }
    }
}

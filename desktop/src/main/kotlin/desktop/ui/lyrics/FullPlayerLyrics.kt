package desktop.ui.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.Song
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private sealed interface LyricsUiState {
    data object Loading : LyricsUiState
    data object Empty : LyricsUiState
    data class Ready(val lyrics: Lyrics) : LyricsUiState
}

/**
 * Center lyrics pane in the full player: fetches real lyrics off the UI thread, cancels when the
 * song changes, highlights the active line (and words when word-timed), keeps it scrolled into
 * view, seeks on click, and offers an opt-in romanization toggle for supported scripts.
 */
@Composable
fun FullPlayerLyricsPane(
    song: Song?,
    positionMs: Long,
    playing: Boolean,
    positionNow: () -> Long,
    lyricsLoader: LyricsLoader,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes

    var uiState by remember(song?.id) {
        mutableStateOf<LyricsUiState>(if (song == null) LyricsUiState.Empty else LyricsUiState.Loading)
    }
    // Romanization is off by default; resets cleanly when the song changes.
    var romanize by remember(song?.id) { mutableStateOf(false) }

    // Fetch off the UI thread; LaunchedEffect cancels automatically when song?.id changes.
    LaunchedEffect(song?.id, lyricsLoader) {
        if (song == null) {
            uiState = LyricsUiState.Empty
            return@LaunchedEffect
        }
        uiState = LyricsUiState.Loading
        val loaded = lyricsLoader.load(song)
        uiState = if (loaded == null || loaded.lines.none { !it.isGap && it.text.isNotBlank() }) {
            LyricsUiState.Empty
        } else {
            LyricsUiState.Ready(loaded)
        }
    }

    // Track exact playback position while playing so word-by-word highlighting stays smooth,
    // without triggering recompositions when the position hasn't changed (safe for Compose UI tests).
    // Read only by the playing line (its words and its bar), so the other lines don't redraw every frame.
    val livePosition = remember(song?.id) { mutableLongStateOf(positionMs) }
    LaunchedEffect(positionMs) {
        livePosition.longValue = positionMs
    }
    LaunchedEffect(playing, song?.id) {
        if (!playing) return@LaunchedEffect
        while (true) {
            delay(16L)
            val current = positionNow()
            if (current != livePosition.longValue) {
                livePosition.longValue = current
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (val current = uiState) {
            LyricsUiState.Loading -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("lyrics_loading"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        color = colors.fullPlayerMuted,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.fullPlayerMuted,
                    )
                }
            }

            LyricsUiState.Empty -> {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("lyrics_empty"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_none),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.fullPlayerMuted,
                    )
                }
            }

            is LyricsUiState.Ready -> {
                val lyrics = current.lyrics
                val canRomanize = remember(lyrics) { DesktopRomanizer.canRomanize(lyrics.lines) }
                val romanizedLines by produceState<List<LyricLine?>?>(
                    initialValue = null,
                    key1 = lyrics,
                    key2 = romanize,
                ) {
                    value = if (romanize && canRomanize) {
                        withContext(Dispatchers.Default) { DesktopRomanizer.romanizeLines(lyrics.lines) }
                    } else {
                        null
                    }
                }

                Column(Modifier.fillMaxSize()) {
                    if (lyrics.synced) {
                        SyncedLyricsList(
                            lyrics = lyrics,
                            romanizedLines = romanizedLines,
                            position = livePosition,
                            onSeek = onSeek,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    } else {
                        PlainLyricsList(
                            lyrics = lyrics,
                            romanizedLines = romanizedLines,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    // Footer: small source label + optional romanization toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = lyricsFooterLabel(lyrics),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fullPlayerOnBg.copy(alpha = 0.5f),
                            modifier = Modifier.testTag("lyrics_source"),
                        )
                        if (canRomanize) {
                            Box(
                                modifier = Modifier
                                    .clip(shapes.pill)
                                    .then(
                                        if (romanize) Modifier.background(colors.fullPlayerButtonBg)
                                        else Modifier.border(
                                            1.dp,
                                            colors.fullPlayerOnBg.copy(alpha = 0.25f),
                                            shapes.pill,
                                        )
                                    )
                                    .clickable { romanize = !romanize }
                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                                    .testTag("lyrics_romanize_toggle"),
                            ) {
                                Text(
                                    text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_romanize),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (romanize) colors.fullPlayerButtonIcon else colors.fullPlayerOnBg.copy(alpha = 0.78f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncedLyricsList(
    lyrics: Lyrics,
    romanizedLines: List<LyricLine?>?,
    position: LongState,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val listState = rememberLazyListState()
    val activeIdx by remember(lyrics, position) { derivedStateOf { activeLineIndex(lyrics.lines, position.longValue) } }

    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0 && activeIdx < lyrics.lines.size) {
            val viewportHeight = listState.layoutInfo.viewportSize.height
            val scrollOffset = if (viewportHeight > 0) -(viewportHeight / 3) else 0
            listState.animateScrollToItem(index = activeIdx, scrollOffset = scrollOffset)
        }
    }

    val lineStyle = MaterialTheme.typography.headlineMedium.copy(
        fontSize = 30.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val romanStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
    )
    val bgVocalStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
    )

    LazyColumn(
        state = listState,
        modifier = modifier.testTag("lyrics_synced"),
        contentPadding = PaddingValues(top = 36.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        itemsIndexed(
            items = lyrics.lines,
            key = { idx, line -> "${idx}_${line.timeMs}" },
        ) { index, line ->
            val isActive = index == activeIdx
            val isPast = activeIdx >= 0 && index < activeIdx
            val align = if (line.alignEnd) TextAlign.End else TextAlign.Start
            val seekTarget = seekTargetForLine(line, synced = true)

            if (line.isGap) {
                Text(
                    text = "•  •  •",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) colors.fullPlayerOnBg.copy(alpha = 0.7f) else colors.fullPlayerSubtle,
                    textAlign = align,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("lyric_line_$index"),
                )
            } else {
                val baseColor = when {
                    isActive -> colors.fullPlayerOnBg
                    isPast -> colors.fullPlayerOnBg.copy(alpha = 0.45f)
                    else -> colors.fullPlayerSubtle
                }
                val romanLine = romanizedLines?.getOrNull(index)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.rounded(10.dp))
                        .then(
                            if (seekTarget != null) Modifier.clickable { onSeek(seekTarget) } else Modifier
                        )
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .testTag("lyric_line_$index"),
                ) {
                    if (isActive && line.isWordSynced) {
                        WordSyncedText(
                            words = line.words,
                            position = position,
                            sungColor = colors.fullPlayerOnBg,
                            unsungColor = colors.fullPlayerOnBg.copy(alpha = 0.35f),
                            style = lineStyle,
                            textAlign = align,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            text = line.text,
                            style = lineStyle,
                            color = baseColor,
                            textAlign = align,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (romanLine != null) {
                        Spacer(Modifier.height(4.dp))
                        if (isActive && romanLine.isWordSynced) {
                            WordSyncedText(
                                words = romanLine.words,
                                position = position,
                                sungColor = colors.fullPlayerOnBg.copy(alpha = 0.85f),
                                unsungColor = colors.fullPlayerOnBg.copy(alpha = 0.32f),
                                style = romanStyle,
                                textAlign = align,
                                modifier = Modifier.fillMaxWidth().testTag("lyric_roman_$index"),
                            )
                        } else {
                            Text(
                                text = romanLine.text,
                                style = romanStyle,
                                color = baseColor.copy(alpha = (baseColor.alpha * 0.82f).coerceAtLeast(0.24f)),
                                textAlign = align,
                                modifier = Modifier.fillMaxWidth().testTag("lyric_roman_$index"),
                            )
                        }
                    }

                    val bgLine = line.backgroundLine
                    if (bgLine != null && bgLine.text.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        if (isActive && bgLine.isWordSynced) {
                            WordSyncedText(
                                words = bgLine.words,
                                position = position,
                                sungColor = colors.fullPlayerOnBg.copy(alpha = 0.8f),
                                unsungColor = colors.fullPlayerOnBg.copy(alpha = 0.3f),
                                style = bgVocalStyle,
                                textAlign = align,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text(
                                text = bgLine.text,
                                style = bgVocalStyle,
                                color = baseColor.copy(alpha = baseColor.alpha * 0.8f),
                                textAlign = align,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (isActive) {
                        Spacer(Modifier.height(8.dp))
                        ActiveLineBar(lyrics.lines, index, position)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlainLyricsList(
    lyrics: Lyrics,
    romanizedLines: List<LyricLine?>?,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val lineStyle = MaterialTheme.typography.headlineSmall.copy(
        fontSize = 24.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Medium,
    )
    val romanStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 15.sp,
        lineHeight = 20.sp,
    )

    LazyColumn(
        modifier = modifier.testTag("lyrics_plain"),
        contentPadding = PaddingValues(top = 24.dp, bottom = 72.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(
            items = lyrics.lines,
            key = { idx, _ -> idx },
        ) { index, line ->
            if (line.text.isBlank()) {
                Spacer(Modifier.height(10.dp))
            } else {
                val romanLine = romanizedLines?.getOrNull(index)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lyric_line_$index"),
                ) {
                    Text(
                        text = line.text,
                        style = lineStyle,
                        color = colors.fullPlayerOnBg.copy(alpha = 0.86f),
                    )
                    if (romanLine != null) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = romanLine.text,
                            style = romanStyle,
                            color = colors.fullPlayerMuted,
                            modifier = Modifier.testTag("lyric_roman_$index"),
                        )
                    }
                }
            }
        }
    }
}

/** The playing line's progress bar; it alone reads the position, so only it redraws as the song plays. */
@Composable
private fun ActiveLineBar(lines: List<LyricLine>, index: Int, position: LongState) {
    val colors = PrismDesktopTheme.colors
    val progress = lineProgress(lines, index, position.longValue).coerceIn(0.06f, 1f)
    Box(
        modifier = Modifier
            .fillMaxWidth(progress)
            .height(3.dp)
            .clip(PrismDesktopTheme.shapes.pill)
            .background(PrismDesktopTheme.spectrumBrush(colors))
            .testTag("lyric_active_bar"),
    )
}

@Composable
private fun WordSyncedText(
    words: List<LyricWord>,
    position: LongState,
    sungColor: Color,
    unsungColor: Color,
    style: TextStyle,
    textAlign: TextAlign,
    modifier: Modifier = Modifier,
) {
    val annotated = buildAnnotatedString {
        for (word in words) {
            val progress = wordProgress(word, position.longValue)
            val color = lerp(unsungColor, sungColor, progress)
            withStyle(SpanStyle(color = color)) {
                append(word.text)
            }
        }
    }
    Text(
        text = annotated,
        style = style,
        textAlign = textAlign,
        modifier = modifier,
    )
}

package com.prism.music.ui.player

import android.widget.Toast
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.prism.music.R
import com.prism.music.data.lyrics.LyricsSyncSession
import com.prism.music.data.model.Song
import com.prism.music.playback.VideoSyncState
import com.prism.music.tr
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismSlider
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.pane
import com.prism.music.ui.components.quietFill
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.MonoStyle
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.rememberHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class SyncStep { TAP, REVIEW }

private const val SEEK_STEP_MS = 5_000L
/**
 * Whether taps on the sync screen may stamp the playhead (1.8.9 review): only while the song being synced is the one
 * playing. After it ends and another starts, the playhead is that song's.
 */
internal fun syncTapAllowed(playingId: String?, syncedId: String): Boolean = playingId == syncedId

private const val PLAY_POLL_MS = 33L
private const val PAUSED_POLL_MS = 100L

/**
 * Full-screen "Sync it yourself" editor (1.8.9, S1): plays the current song while the listener taps
 * as each line starts, then lets them shift all lines earlier/later or adjust/re-stamp individual
 * lines before saving as valid LRC on the phone.
 */
@Composable
fun LyricsSyncDialog(
    song: Song,
    lyricsState: LyricsState,
    onDismiss: () -> Unit,
) {
    val c = LocalContainer.current
    val pc = c.player
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // The song being synced is the one the screen opened on, for as long as it's open (1.8.9 review): when the song
    // ends and the next one starts, the taps so far stay (and are saved to this song); taps and seeks wait until this
    // song plays again, since the playhead would be another song's.
    val syncSong = remember { song }
    val syncState = remember { lyricsState }
    val playingSong by pc.currentSong.collectAsState()
    val here = syncTapAllowed(playingSong?.id, syncSong.id)
    val playingNow by pc.isPlaying.collectAsState()
    val isPlaying = playingNow && here
    val videoSync by pc.videoSync.collectAsState()
    val videoLagMs = (videoSync as? VideoSyncState.Synced)?.lagMs ?: 0L

    /** Live playback position in the song's own audio timeline (independent of any old lyric offset). */
    fun livePositionMs(): Long = (pc.position - videoLagMs).coerceAtLeast(0L)

    // Keep the screen awake while the listener taps through the song.
    DisposableEffect(Unit) {
        val prev = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = prev }
    }

    // Smooth playhead readout for the scrubber and live preview highlight.
    var positionMs by remember { mutableLongStateOf(livePositionMs()) }
    LaunchedEffect(isPlaying, videoLagMs, here) {
        while (here) {
            positionMs = livePositionMs()
            delay(if (isPlaying) PLAY_POLL_MS else PAUSED_POLL_MS)
        }
    }

    val sourceLines = remember { syncState.lines }
    val hadExistingTimings = remember(sourceLines) { sourceLines.any { !it.isGap && it.timeMs >= 0L } }
    var session by remember { mutableStateOf(LyricsSyncSession.fromLines(sourceLines, keepTimings = false)) }
    var step by remember { mutableStateOf(SyncStep.TAP) }
    var totalNudgeMs by remember { mutableLongStateOf(0L) }
    var saving by remember { mutableStateOf(false) }

    val durationMs = ((if (here) pc.duration.takeIf { it > 0L } else null) ?: (syncSong.durationSec * 1000L)).coerceAtLeast(1L)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LyricsSyncContent(
                songTitle = com.prism.music.data.SongVersions.shownOf(syncSong).title,
                songArtist = com.prism.music.data.SongVersions.shownOf(syncSong).artistText,
                session = session,
                step = step,
                totalNudgeMs = totalNudgeMs,
                hadExistingTimings = hadExistingTimings,
                isPlaying = isPlaying,
                canTap = here,
                positionMs = positionMs,
                durationMs = durationMs,
                saving = saving,
                onClose = onDismiss,
                onTogglePlay = { if (here) pc.togglePlay() },
                onRestart = {
                    if (here) {
                        pc.seekTo(videoLagMs.coerceAtLeast(0L))
                        positionMs = 0L
                        if (!isPlaying) pc.togglePlay()
                    }
                },
                onSeekBy = { delta ->
                    if (here) {
                        pc.seekBy(delta)
                        positionMs = (positionMs + delta).coerceIn(0L, durationMs)
                    }
                },
                onSeekTo = { target ->
                    if (here) {
                        pc.seekTo((target + videoLagMs).coerceAtLeast(0L))
                        positionMs = target.coerceIn(0L, durationMs)
                    }
                },
                onTapLine = tap@{
                    if (!here) return@tap
                    val now = livePositionMs()
                    val next = session.tap(now)
                    session = next
                    if (next.isComplete) step = SyncStep.REVIEW
                },
                onUndo = {
                    session = session.undo()
                },
                onOpenReview = {
                    step = SyncStep.REVIEW
                },
                onAdjustExisting = {
                    session = LyricsSyncSession.fromLines(sourceLines, keepTimings = true)
                    totalNudgeMs = 0L
                    step = SyncStep.REVIEW
                },
                onBackToTap = {
                    session = session.reset()
                    totalNudgeMs = 0L
                    step = SyncStep.TAP
                },
                onNudgeAll = { delta ->
                    session = session.nudgeAll(delta)
                    totalNudgeMs += delta
                },
                onNudgeLine = { index, delta ->
                    session = session.nudgeLine(index, delta)
                },
                onStampLineNow = { index ->
                    if (here) session = session.setLineTime(index, livePositionMs())
                },
                onSave = {
                    if (saving || !session.canSave) return@LyricsSyncContent
                    val lrc = session.toLrc()
                    if (lrc.isBlank()) return@LyricsSyncContent
                    saving = true
                    scope.launch {
                        val ok = syncState.saveUserSynced(lrc)
                        if (ok) {
                            // Clear any old per-song timing offset so the freshly synced timestamps line up as tapped
                            // (the offset is the playing song's: only when that is still this one).
                            if (syncTapAllowed(pc.currentSong.value?.id, syncSong.id)) pc.setLyricOffset(0L)
                            Toast.makeText(context, tr(R.string.sync_lyrics_saved), Toast.LENGTH_SHORT).show()
                            onDismiss()
                        } else {
                            saving = false
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun LyricsSyncContent(
    songTitle: String,
    songArtist: String,
    session: LyricsSyncSession,
    step: SyncStep,
    totalNudgeMs: Long,
    hadExistingTimings: Boolean,
    isPlaying: Boolean,
    /** False while another song plays: taps wait for this song to play again. */
    canTap: Boolean = true,
    positionMs: Long,
    durationMs: Long,
    saving: Boolean,
    onClose: () -> Unit,
    onTogglePlay: () -> Unit,
    onRestart: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onTapLine: () -> Unit,
    onUndo: () -> Unit,
    onOpenReview: () -> Unit,
    onAdjustExisting: () -> Unit,
    onBackToTap: () -> Unit,
    onNudgeAll: (Long) -> Unit,
    onNudgeLine: (Int, Long) -> Unit,
    onStampLineNow: (Int) -> Unit,
    onSave: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("lyricsSyncScreen"),
    ) {
        // ---- Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(PrismIcons.Close, tr(R.string.close), tint = scheme.onSurface)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(tr(R.string.sync_lyrics_title), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (songArtist.isBlank()) songTitle else "$songTitle · $songArtist",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (step) {
                SyncStep.TAP -> when {
                    session.canSave -> PrismTextButton(onClick = onOpenReview) { Text(tr(R.string.sync_lyrics_review)) }
                    hadExistingTimings -> PrismTextButton(onClick = onAdjustExisting) { Text(tr(R.string.sync_lyrics_adjust_existing)) }
                }
                SyncStep.REVIEW -> PrismTextButton(onClick = onBackToTap) { Text(tr(R.string.sync_lyrics_re_tap)) }
            }
        }

        // ---- Playback deck (always available so the listener can play, pause, rewind or restart smoothly)
        PlaybackBar(
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            onTogglePlay = { haptics.tick(); onTogglePlay() },
            onRestart = { haptics.tick(); onRestart() },
            onSeekBy = { haptics.tick(); onSeekBy(it) },
            onSeekTo = onSeekTo,
        )

        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))

        // ---- Main step body
        when (step) {
            SyncStep.TAP -> TapStepBody(
                session = session,
                canTap = canTap,
                onTapLine = { haptics.click(); onTapLine() },
                onUndo = { haptics.tick(); onUndo() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            SyncStep.REVIEW -> ReviewStepBody(
                session = session,
                totalNudgeMs = totalNudgeMs,
                positionMs = positionMs,
                saving = saving,
                onNudgeAll = { haptics.tick(); onNudgeAll(it) },
                onNudgeLine = { i, d -> haptics.tick(); onNudgeLine(i, d) },
                onStampLineNow = { i -> haptics.click(); onStampLineNow(i) },
                onPlayLine = { ms -> haptics.tick(); onSeekTo(ms); if (!isPlaying) onTogglePlay() },
                onSave = { haptics.click(); onSave() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PlaybackBar(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onRestart: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        val fraction = (positionMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        PrismSlider(
            value = fraction,
            onValueChange = { onSeekTo((it * durationMs).toLong()) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                LyricsSyncSession.formatDisplayTime(positionMs),
                style = MonoStyle,
                color = scheme.onSurfaceVariant,
            )
            Text(
                formatTime(durationMs),
                style = MonoStyle,
                color = scheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportChip(PrismIcons.Refresh, tr(R.string.sync_lyrics_restart), onClick = onRestart)
            TransportChip(PrismIcons.Backward, tr(R.string.sync_lyrics_rewind), label = "−5s", onClick = { onSeekBy(-SEEK_STEP_MS) })
            Box(
                Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(scheme.onSurface)
                    .clickable(onClickLabel = if (isPlaying) tr(R.string.widget_pause) else tr(R.string.widget_play), onClick = onTogglePlay)
                    .testTag("syncPlayPause"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isPlaying) PrismIcons.Pause else PrismIcons.Play,
                    contentDescription = if (isPlaying) tr(R.string.widget_pause) else tr(R.string.widget_play),
                    tint = scheme.surface,
                    modifier = Modifier.size(24.dp),
                )
            }
            TransportChip(PrismIcons.Forward, tr(R.string.sync_lyrics_forward), label = "+5s", onClick = { onSeekBy(SEEK_STEP_MS) })
        }
    }
}

@Composable
private fun TransportChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    label: String? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(quietFill())
            .clickable(onClickLabel = description, onClick = onClick)
            .padding(horizontal = if (label == null) 12.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, description, Modifier.size(18.dp), tint = scheme.onSurface)
        if (label != null) Text(label, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
    }
}

@Composable
private fun TapStepBody(
    session: LyricsSyncSession,
    canTap: Boolean,
    onTapLine: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val listState = rememberLazyListState()

    // Keep the next line to stamp comfortably visible near the top-middle as the listener taps through.
    LaunchedEffect(session.cursor) {
        if (session.lines.isNotEmpty()) {
            val target = (session.cursor - 1).coerceIn(0, session.lines.lastIndex)
            listState.animateScrollToItem(target)
        }
    }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tr(R.string.sync_lyrics_progress, session.stampedCount, session.total),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            if (session.stampedCount == 0) {
                Text(
                    tr(R.string.sync_lyrics_tap_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(session.lines) { index, line ->
                val isCurrent = index == session.cursor
                val isStamped = line.timeMs != null
                val shape = RoundedCornerShape(14.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(
                            when {
                                isCurrent -> scheme.primary.copy(alpha = 0.14f)
                                isStamped -> scheme.surfaceContainerLow
                                else -> Color.Transparent
                            },
                        )
                        .then(if (isCurrent) Modifier.border(1.5.dp, scheme.primary.copy(alpha = 0.65f), shape) else Modifier)
                        .padding(horizontal = 14.dp, vertical = if (isCurrent) 14.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        line.timeMs?.let { LyricsSyncSession.formatDisplayTime(it) } ?: "—:—",
                        style = MonoStyle,
                        color = when {
                            isCurrent -> scheme.primary
                            isStamped -> scheme.onSurfaceVariant
                            else -> scheme.onSurfaceVariant.copy(alpha = 0.4f)
                        },
                        modifier = Modifier.width(66.dp),
                    )
                    Text(
                        line.text,
                        style = if (isCurrent) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        else MaterialTheme.typography.bodyLarge,
                        color = when {
                            isCurrent -> scheme.onSurface
                            isStamped -> scheme.onSurface.copy(alpha = 0.65f)
                            else -> scheme.onSurface.copy(alpha = 0.55f)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ---- Fixed bottom dock: Undo + large Tap button
        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrismOutlinedButton(
                onClick = onUndo,
                enabled = session.canUndo,
                modifier = Modifier.height(56.dp).testTag("syncUndoButton"),
                contentPadding = PaddingValues(horizontal = 18.dp),
            ) {
                Icon(PrismIcons.Undo, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(R.string.undo))
            }
            val isLast = session.cursor == session.lines.lastIndex
            PrismButton(
                onClick = onTapLine,
                enabled = canTap && !session.isComplete,
                modifier = Modifier.weight(1f).height(56.dp).testTag("syncTapButton"),
            ) {
                Text(
                    if (isLast) tr(R.string.sync_lyrics_tap_last) else tr(R.string.sync_lyrics_tap_line),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun ReviewStepBody(
    session: LyricsSyncSession,
    totalNudgeMs: Long,
    positionMs: Long,
    saving: Boolean,
    onNudgeAll: (Long) -> Unit,
    onNudgeLine: (Int, Long) -> Unit,
    onStampLineNow: (Int) -> Unit,
    onPlayLine: (Long) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val ui = LocalUi.current
    var selectedIndex by remember { mutableIntStateOf(-1) }

    // Highlight the line playing right now so the listener can verify their sync live.
    val playingIndex = remember(session.lines, positionMs) {
        var idx = -1
        for (i in session.lines.indices) {
            val t = session.lines[i].timeMs ?: continue
            if (t <= positionMs) idx = i
        }
        idx
    }

    fun fmtSigned(ms: Long): String {
        val sign = if (ms > 0) "+" else if (ms < 0) "−" else ""
        return sign + "%.2f s".format(java.util.Locale.ROOT, abs(ms) / 1000f)
    }

    Column(modifier) {
        // ---- Global nudge card
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .pane(ui.card, scheme.surfaceContainerHigh)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.sync_lyrics_nudge_all), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (totalNudgeMs != 0L) {
                    Text(
                        tr(R.string.sync_lyrics_nudge_by, fmtSigned(totalNudgeMs)),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-500L to "−0.5 s", -250L to "−0.25 s", 250L to "+0.25 s", 500L to "+0.5 s").forEach { (delta, label) ->
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(quietFill())
                            .clickable { onNudgeAll(delta) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp)) {
                Text(tr(R.string.earlier), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(tr(R.string.later), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
        }

        Text(
            tr(R.string.sync_lyrics_tap_line_to_adjust),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        // ---- Line-by-line review & single-line adjustment list
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(session.lines) { index, line ->
                val isSelected = index == selectedIndex
                val isPlayingLine = index == playingIndex
                val shape = RoundedCornerShape(14.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(
                            when {
                                isSelected -> scheme.primary.copy(alpha = 0.13f)
                                isPlayingLine -> scheme.surfaceContainerHigh
                                else -> scheme.surfaceContainerLow
                            },
                        )
                        .then(if (isSelected) Modifier.border(1.dp, scheme.primary.copy(alpha = 0.55f), shape) else Modifier)
                        .clickable {
                            selectedIndex = if (isSelected) -1 else index
                            line.timeMs?.let(onPlayLine)
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            line.timeMs?.let { LyricsSyncSession.formatDisplayTime(it) } ?: "—:—",
                            style = MonoStyle,
                            color = if (isPlayingLine || isSelected) scheme.primary else scheme.onSurfaceVariant,
                            modifier = Modifier.width(66.dp),
                        )
                        Text(
                            line.text,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (isPlayingLine) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = scheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (line.timeMs != null) {
                            IconButton(
                                onClick = { onPlayLine(line.timeMs) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(PrismIcons.Play, tr(R.string.sync_lyrics_play_line), Modifier.size(16.dp), tint = scheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (isSelected) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(-250L to "−0.25", -100L to "−0.1", 100L to "+0.1", 250L to "+0.25").forEach { (delta, label) ->
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(quietFill())
                                        .clickable { onNudgeLine(index, delta) }
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurface)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(scheme.primary.copy(alpha = 0.2f))
                                    .clickable { onStampLineNow(index) }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(tr(R.string.sync_lyrics_stamp_now), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                            }
                        }
                    }
                }
            }
        }

        // ---- Fixed bottom Save button
        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            PrismButton(
                onClick = onSave,
                enabled = session.canSave && !saving,
                modifier = Modifier.fillMaxWidth().height(52.dp).testTag("syncSaveButton"),
            ) {
                Text(tr(R.string.save), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

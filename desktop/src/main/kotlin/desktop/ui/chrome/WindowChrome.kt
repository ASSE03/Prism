package desktop.ui.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.music.R
import com.prism.music.data.model.PlaylistItem
import com.prism.music.tr
import desktop.player.PlayerState
import desktop.player.RepeatMode
import desktop.signin.SignInStrings
import desktop.ui.about.AboutStrings
import desktop.ui.components.CoverArt
import desktop.ui.components.InteractiveBar
import desktop.ui.components.PrismLogo
import desktop.ui.signin.SignInIcons
import desktop.ui.components.formatTimeMs
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

/** Custom title bar matching mockup-home: Prism logo, history arrows, theme/mini toggles, Windows caption buttons. */
@Composable
fun DesktopTitleBar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onToggleMiniPlayer: () -> Unit,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    onDarkSurface: Boolean = false,
    modifier: Modifier = Modifier,
    /** The theme menu (mode, Look code, reset); null keeps the plain light/dark toggle ([onToggleTheme]). */
    themeMenu: ThemeMenuActions? = null,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val fg = if (onDarkSurface) colors.fullPlayerMuted else colors.titleBarText

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(spacing.titleBarHeight)
            .pointerInput(onToggleMaximize) {
                detectTapGestures(onDoubleTap = { onToggleMaximize() })
            }
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrismLogo(size = 14.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Prism",
            style = MaterialTheme.typography.labelMedium,
            color = fg,
        )
        Spacer(Modifier.width(12.dp))
        TitleIconButton(
            icon = PrismIcons.Back,
            description = tr(R.string.back),
            tint = if (canGoBack) fg else fg.copy(alpha = 0.3f),
            enabled = canGoBack,
            onClick = onBack,
            tag = "nav_back",
        )
        TitleIconButton(
            icon = PrismIcons.Forward,
            description = tr(R.string.d_forward),
            tint = if (canGoForward) fg else fg.copy(alpha = 0.3f),
            enabled = canGoForward,
            onClick = onForward,
            tag = "nav_forward",
        )
        Spacer(Modifier.weight(1f))
        TitleIconButton(
            icon = PrismIcons.MiniWindow,
            description = tr(R.string.d_mini_player),
            tint = fg,
            onClick = onToggleMiniPlayer,
            tag = "title_mini_player",
        )
        if (themeMenu != null) ThemeMenuButton(themeMenu, isDark, fg)
        else TitleIconButton(
            icon = if (isDark) PrismIcons.ThemeSun else PrismIcons.ThemeMoon,
            description = if (isDark) tr(R.string.d_switch_to_light) else tr(R.string.d_switch_to_dark),
            tint = fg,
            onClick = onToggleTheme,
            tag = "title_theme_toggle",
        )
        Spacer(Modifier.width(6.dp))
        CaptionButton(PrismIcons.Minimize, tr(R.string.d_minimize), fg, onMinimize)
        CaptionButton(PrismIcons.Maximize, tr(R.string.d_maximize), fg, onToggleMaximize)
        CaptionButton(PrismIcons.Close, tr(R.string.close), fg, onClose)
    }
}

@Composable
private fun TitleIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
    tag: String = "",
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(PrismDesktopTheme.shapes.keycap)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (tag.isNotEmpty()) Modifier.testTag(tag) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun CaptionButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(46.dp)
            .fillMaxHeight()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(13.dp))
    }
}

/** Left navigation sidebar matching mockup-home. */
@Composable
fun DesktopSidebar(
    currentRoute: Route,
    searchQuery: String,
    searchFocusRequester: FocusRequester,
    onSearchQueryChange: (String) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onNavigate: (Route) -> Unit,
    playlists: List<PlaylistItem> = emptyList(),
    modifier: Modifier = Modifier,
    /** The account signed in (its name), or null: the foot's account item says "Sign in" then. */
    accountName: String? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    Row(modifier.width(spacing.sidebarWidth).fillMaxHeight()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Search input box with Ctrl K badge
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(shapes.searchBox)
                        .background(colors.searchFieldBg)
                        .border(1.dp, colors.sidebarBorder, shapes.searchBox)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = PrismIcons.Search,
                        contentDescription = tr(R.string.search),
                        tint = colors.searchPlaceholder,
                        modifier = Modifier.size(16.dp),
                    )
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = tr(R.string.search),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.searchPlaceholder,
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { value ->
                                onSearchQueryChange(value)
                                if (value.isNotBlank() && currentRoute !is Route.Search) {
                                    onNavigate(Route.Search(value))
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.material.onSurface),
                            cursorBrush = SolidColor(colors.material.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onSearchSubmit(searchQuery) }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester)
                                .onFocusChanged { onSearchFocusChanged(it.isFocused) }
                                .testTag("sidebar_search_input"),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(shapes.keycap)
                            .border(1.dp, colors.keycapBorder, shapes.keycap)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "Ctrl K",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, letterSpacing = 0.sp),
                            color = colors.keycapText,
                            maxLines = 1,
                        )
                    }
                }

                SidebarNavItem(tr(R.string.home), PrismIcons.Home, currentRoute is Route.Home, "nav_home") { onNavigate(Route.Home) }
                SidebarNavItem(tr(R.string.explore), PrismIcons.Explore, currentRoute is Route.Explore, "nav_explore") { onNavigate(Route.Explore) }
                SidebarNavItem(tr(R.string.library), PrismIcons.Library, currentRoute is Route.Library, "nav_library") { onNavigate(Route.Library) }
                SidebarNavItem(tr(R.string.replay_2), PrismIcons.Replay, currentRoute is Route.Replay, "nav_replay") { onNavigate(Route.Replay) }

                if (playlists.isNotEmpty()) {
                    Text(
                        text = tr(R.string.playlists).uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.sectionEyebrow,
                        modifier = Modifier.padding(start = 10.dp, top = 18.dp, bottom = 6.dp),
                    )

                    playlists.forEach { playlist ->
                        val selected = currentRoute is Route.PlaylistPage && currentRoute.id == playlist.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shapes.rounded(9.dp))
                                .then(if (selected) Modifier.background(colors.navActiveBg) else Modifier)
                                .clickable { onNavigate(Route.PlaylistPage(playlist.id, playlist.title)) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("sidebar_playlist_${playlist.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CoverArt(
                                thumbnail = playlist.thumbnail,
                                seedKey = playlist.id.ifBlank { playlist.title },
                                shape = shapes.playlistArt,
                                useSpectrumSwatch = playlist.id == "LM",
                                modifier = Modifier.size(30.dp),
                            )
                            Text(
                                text = playlist.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) colors.navActiveText else colors.navText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            // A secondary item, kept at the foot of the sidebar: About (version and open-source licenses).
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
                // The account area: sign in, or the account signed in (its page has Sign out).
                SidebarNavItem(accountName?.ifBlank { null } ?: SignInStrings.SIGN_IN, SignInIcons.Person, currentRoute is Route.SignIn, "nav_signin") {
                    onNavigate(Route.SignIn)
                }
                SidebarNavItem(com.prism.music.tr(com.prism.music.R.string.settings), com.prism.music.ui.theme.PrismIcons.Settings, currentRoute is Route.Settings, "nav_settings") {
                    onNavigate(Route.Settings())
                }
                SidebarNavItem(AboutStrings.ABOUT, PrismIcons.Info, currentRoute is Route.About, "nav_about") { onNavigate(Route.About) }
            }
        }
        // Subtle right hairline divider
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.sidebarBorder))
    }
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier
                    .shadow(2.dp, shapes.navItem, ambientColor = Color.Black.copy(alpha = 0.08f))
                    .background(colors.navActiveBg, shapes.navItem)
                else Modifier
            )
            .clip(shapes.navItem)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) colors.navActiveText else colors.navText,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            ),
            color = if (selected) colors.navActiveText else colors.navText,
            maxLines = 1,
        )
    }
}

/** Persistent bottom player bar matching mockup-home. */
@Composable
fun BottomPlayerBar(
    state: PlayerState,
    liked: Boolean,
    lyricsActive: Boolean,
    queueActive: Boolean,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing
    val song = state.current

    Column(modifier.fillMaxWidth().background(colors.playerBarBg)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.playerBarBorder))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(spacing.playerBarHeight)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Now playing info
            Row(
                modifier = Modifier.width(280.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CoverArt(
                    thumbnail = song?.thumbnail,
                    seedKey = song?.title ?: "prism",
                    shape = shapes.smallArt,
                    modifier = Modifier
                        .size(52.dp)
                        .clickable(onClick = onOpenFullPlayer)
                        .testTag("player_bar_cover"),
                    contentDescription = song?.title ?: tr(R.string.d_album_cover),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onOpenFullPlayer),
                ) {
                    Text(
                        text = song?.title ?: tr(R.string.widget_nothing),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.material.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("player_bar_title"),
                    )
                    Text(
                        text = song?.artistText ?: tr(R.string.d_pick_a_song_to_play),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("player_bar_artist"),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(shapes.pill)
                        .clickable(onClick = onToggleLike)
                        .testTag("player_bar_like"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (liked) PrismIcons.HeartFilled else PrismIcons.HeartOutline,
                        contentDescription = if (liked) tr(R.string.unlike) else tr(R.string.widget_like),
                        tint = if (liked) colors.likeActive else colors.material.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Center: Transport + seek bar
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    TransportIconButton(
                        icon = PrismIcons.Shuffle,
                        description = tr(R.string.shuffle),
                        tint = if (state.shuffle) colors.material.primary else colors.navText,
                        onClick = onToggleShuffle,
                        tag = "player_bar_shuffle",
                    )
                    TransportIconButton(
                        icon = PrismIcons.SkipPrevious,
                        description = tr(R.string.widget_previous),
                        tint = colors.navText,
                        onClick = onPrevious,
                        tag = "player_bar_prev",
                    )
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(shapes.pill)
                            .background(colors.playButtonBg)
                            .clickable(onClick = onTogglePlay)
                            .semantics { contentDescription = if (state.playing) tr(R.string.widget_pause) else tr(R.string.widget_play) }
                            .testTag("player_bar_play_pause"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (state.playing) PrismIcons.Pause else PrismIcons.Play,
                            contentDescription = if (state.playing) tr(R.string.widget_pause) else tr(R.string.widget_play),
                            tint = colors.playButtonIcon,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    TransportIconButton(
                        icon = PrismIcons.SkipNext,
                        description = tr(R.string.widget_next),
                        tint = colors.navText,
                        onClick = onNext,
                        tag = "player_bar_next",
                    )
                    Box(contentAlignment = Alignment.Center) {
                        TransportIconButton(
                            icon = PrismIcons.Repeat,
                            description = tr(R.string.d_repeat_state, state.repeat.name.lowercase()),
                            tint = if (state.repeat != RepeatMode.OFF) colors.material.primary else colors.navText,
                            onClick = onCycleRepeat,
                            tag = "player_bar_repeat",
                        )
                        if (state.repeat == RepeatMode.ONE) {
                            Text(
                                text = "1",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                color = colors.material.primary,
                            )
                        }
                    }
                }

                val progress = if (state.durationMs > 0) {
                    (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = formatTimeMs(state.positionMs),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                        color = colors.searchPlaceholder,
                        modifier = Modifier.testTag("player_bar_position"),
                    )
                    InteractiveBar(
                        fraction = progress,
                        onChange = { frac ->
                            if (state.durationMs > 0) onSeek((frac * state.durationMs).toLong())
                        },
                        useSpectrumFill = true,
                        modifier = Modifier.weight(1f).testTag("player_bar_seek"),
                    )
                    Text(
                        text = formatTimeMs(state.durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                        color = colors.searchPlaceholder,
                        modifier = Modifier.testTag("player_bar_duration"),
                    )
                }
            }

            // Right: Lyrics, Queue, Volume
            Row(
                modifier = Modifier.width(280.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarPillChip(tr(R.string.lyrics), lyricsActive, onOpenLyrics, "player_bar_lyrics")
                Spacer(Modifier.width(8.dp))
                BarPillChip(tr(R.string.queue), queueActive, onOpenQueue, "player_bar_queue")
                Spacer(Modifier.width(12.dp))
                TransportIconButton(
                    icon = if (state.volume <= 0.001f) PrismIcons.VolumeOff else PrismIcons.VolumeUp,
                    description = if (state.volume <= 0.001f) tr(R.string.unmute) else tr(R.string.mute),
                    tint = colors.navText,
                    onClick = onToggleMute,
                    tag = "player_bar_mute",
                )
                Spacer(Modifier.width(6.dp))
                InteractiveBar(
                    fraction = state.volume,
                    onChange = onVolumeChange,
                    fillColor = colors.volumeFilled,
                    modifier = Modifier.width(84.dp).testTag("player_bar_volume"),
                )
            }
        }
    }
}

@Composable
private fun TransportIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
    tag: String,
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(PrismDesktopTheme.shapes.pill)
            .clickable(onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun BarPillChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Box(
        modifier = Modifier
            .clip(shapes.pill)
            .then(
                if (active) Modifier.background(colors.chipActiveBg)
                else Modifier.border(1.dp, colors.chipBorder, shapes.pill)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) colors.chipActiveText else colors.navText,
        )
    }
}

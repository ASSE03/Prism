package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.spotify.SpotifyGuard
import com.prism.music.data.spotify.SpotifyOAuth
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.spotify.DesktopSpotify
import desktop.ui.settings.Group
import desktop.ui.settings.StateLine
import kotlinx.coroutines.launch

/** Tags for tests. */
object SpotifyPageTags {
    const val ROW = "spotify_row"
    const val PAGE = "spotify_page"
    const val CLIENT_ID = "spotify_client_id"
    const val CONNECT = "spotify_connect"
    const val CANCEL = "spotify_cancel"
    const val COPY_REDIRECT = "spotify_copy_redirect"
    const val PLAYLISTS = "spotify_playlists"
    const val KEEP_IN_STEP = "spotify_keep_in_step"
    const val REFRESH = "spotify_refresh"
    const val DISCONNECT = "spotify_disconnect"
    const val DISCONNECT_YES = "spotify_disconnect_yes"
    const val MESSAGE = "spotify_message"
}

/** What Accounts & sharing's Spotify row says: who is connected, or how the connection stands. */
internal fun spotifyRowValue(c: DesktopSpotify.Connection): String = when (c) {
    is DesktopSpotify.Connection.Connected -> tr(R.string.spot_connected_as, c.name)
    DesktopSpotify.Connection.Waiting -> tr(R.string.spot_waiting)
    DesktopSpotify.Connection.Revoked -> tr(R.string.spot_reconnect)
    else -> tr(R.string.cn_not_connected)
}

/**
 * Spotify with the listener's own developer app, as the phone's Accounts & sharing has it: not connected (or the access
 * taken back), the steps to make the app in Spotify's dashboard with the redirect address to copy, the Client ID and
 * Connect; connected, "Your playlists" and Keep in step, Refresh now, and Disconnect.
 */
@Composable
fun SpotifyPage(spotify: DesktopSpotify, copy: (String) -> Unit, openLink: (String) -> Boolean, onBack: () -> Unit) {
    val connection by spotify.connection.collectAsState()
    SubPageFrame(tr(R.string.spotify), tr(R.string.spot_official), onBack, SpotifyPageTags.PAGE) {
        when (val c = connection) {
            is DesktopSpotify.Connection.Connected -> Connected(spotify, c.name)
            else -> SetUp(spotify, c, copy, openLink)
        }
    }
}

@Composable
private fun SetUp(spotify: DesktopSpotify, connection: DesktopSpotify.Connection, copy: (String) -> Unit, openLink: (String) -> Boolean) {
    var clientId by remember { mutableStateOf(spotify.store.clientId) }
    val valid = SpotifyOAuth.validClientId(clientId)
    val reconnect = connection == DesktopSpotify.Connection.Revoked
    Group(tr(R.string.spot_set_up), info = tr(R.string.spot_set_up_info) + "\n\n" + tr(R.string.d_spot_about)) {
        Column(Modifier.fillMaxWidth()) {
            if (reconnect) StateLine(tr(R.string.spot_revoked)) else {
                StateLine(tr(R.string.spot_intro))
                StateLine(tr(R.string.spot_premium_note))
            }
            StateLine(tr(R.string.spot_step_1))
            LinkRow(tr(R.string.spot_open_dashboard), value = DASHBOARD.removePrefix("https://"), external = true) { openLink(DASHBOARD) }
            StateLine(tr(R.string.d_spot_step_2))
            StateLine(tr(R.string.d_spot_step_3))
            LinkRow(
                tr(R.string.spot_redirect_uri), Modifier.testTag(SpotifyPageTags.COPY_REDIRECT), value = SpotifyOAuth.REDIRECT_TO_REGISTER, action = true,
            ) { copy(SpotifyOAuth.REDIRECT_TO_REGISTER) }
            StateLine(tr(R.string.d_spot_step_4))
            StateLine(tr(R.string.spot_step_5))
            StateLine(tr(R.string.d_spot_step_6))
            OutlinedTextField(
                clientId, { clientId = it.trim() }, singleLine = true,
                label = { Text(tr(R.string.spot_client_id)) },
                isError = clientId.isNotEmpty() && !valid,
                supportingText = if (clientId.isNotEmpty() && !valid) ({ Text(tr(R.string.spot_client_id_invalid)) }) else null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag(SpotifyPageTags.CLIENT_ID),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (connection == DesktopSpotify.Connection.Waiting) {
                    Text(tr(R.string.spot_waiting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { spotify.cancelConnect() }, modifier = Modifier.testTag(SpotifyPageTags.CANCEL)) { Text(tr(R.string.cancel)) }
                } else {
                    Button(onClick = { spotify.connect(clientId) }, enabled = valid, modifier = Modifier.testTag(SpotifyPageTags.CONNECT)) {
                        Text(if (reconnect) tr(R.string.spot_reconnect) else tr(R.string.spot_connect))
                    }
                }
            }
            (connection as? DesktopSpotify.Connection.Failed)?.let { f ->
                Text(
                    f.message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag(SpotifyPageTags.MESSAGE),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun Connected(spotify: DesktopSpotify, name: String) {
    val o by spotify.options.collectAsState()
    val guard by spotify.guard.state.collectAsState()
    val shown by spotify.shown.collectAsState()
    val refreshing by spotify.refreshing.collectAsState()
    val scope = rememberCoroutineScope()
    var disconnecting by remember { mutableStateOf(false) }
    var forgetClientId by remember { mutableStateOf(false) }

    if (disconnecting) AlertDialog(
        onDismissRequest = { disconnecting = false },
        title = { Text(tr(R.string.spot_disconnect_title)) },
        text = {
            Column {
                Text(tr(R.string.spot_disconnect_text))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(forgetClientId, { forgetClientId = it })
                    Text(tr(R.string.spot_forget_client_id))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { disconnecting = false; scope.launch { spotify.disconnect(forgetClientId) } },
                modifier = Modifier.testTag(SpotifyPageTags.DISCONNECT_YES),
            ) { Text(tr(R.string.disconnect)) }
        },
        dismissButton = { TextButton(onClick = { disconnecting = false }) { Text(tr(R.string.cancel)) } },
    )

    Group(tr(R.string.spotify)) {
        StateLine(tr(R.string.spot_connected_as, name))
        val status = when (guard) {
            SpotifyGuard.State.OK -> if (o.playlists && shown.isNotEmpty()) tr(R.string.spot_playlists_count, shown.size) else null
            SpotifyGuard.State.NOT_ANSWERING -> tr(R.string.spot_not_answering)
            SpotifyGuard.State.PAUSED -> tr(R.string.spot_paused)
        }
        val notYours = if (o.playlists) spotify.notYours else 0
        val followed = if (notYours > 0) {
            "\n\n" + tr(R.string.spot_playlists_not_yours, notYours) + "\n" + tr(R.string.spot_followed_why) + "\n" + tr(R.string.spot_followed_steps)
        } else ""
        SwitchRow(
            tr(R.string.spot_playlists), o.playlists, Modifier.testTag(SpotifyPageTags.PLAYLISTS),
            value = status ?: tr(R.string.spot_playlists_sub), info = tr(R.string.spot_playlists_info) + followed,
        ) { spotify.setPlaylists(it) }
        if (o.playlists) {
            SwitchRow(
                tr(R.string.spot_keep_in_step), o.keepInStep, Modifier.testTag(SpotifyPageTags.KEEP_IN_STEP),
                value = tr(R.string.d_spot_keep_in_step_sub), info = tr(R.string.d_spot_keep_in_step_info),
            ) { spotify.setKeepInStep(it) }
            LinkRow(
                if (refreshing) tr(R.string.spot_refreshing) else tr(R.string.spot_refresh_now), Modifier.testTag(SpotifyPageTags.REFRESH),
                action = true, enabled = !refreshing,
            ) { spotify.refreshNow() }
        }
        StateLine(tr(R.string.d_spot_later))
    }
    Group(tr(R.string.spot_connection)) {
        LinkRow(
            tr(R.string.cn_disconnect_spotify), Modifier.testTag(SpotifyPageTags.DISCONNECT), value = tr(R.string.spot_disconnect_sub), action = true,
        ) { disconnecting = true }
    }
}

/** Spotify's developer dashboard, where the listener makes their app (the phone's Spotify.DASHBOARD). */
private const val DASHBOARD = "https://developer.spotify.com/dashboard"

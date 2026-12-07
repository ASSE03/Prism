package desktop.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.stream.StreamResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** The spike's window: search with Prism's own engine, and resolve a song's stream (no playback yet). */
fun main() = application {
    val http = remember { OkHttpClient() }
    val settings = remember { SettingsRepository(AppSettings()) }
    val inner = remember { InnerTube(http, { settings.current }) }
    val ytm = remember { YouTubeMusic(inner) }
    val resolver = remember { StreamResolver(android.content.Context(), http, settings, inner) }
    Window(onCloseRequest = ::exitApplication, title = "Prism (desktop spike)", state = rememberWindowState(width = 900.dp, height = 640.dp)) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            Surface(Modifier.fillMaxSize()) {
                var query by remember { mutableStateOf("") }
                var songs by remember { mutableStateOf(emptyList<Song>()) }
                var status by remember { mutableStateOf("Search YouTube Music") }
                val scope = rememberCoroutineScope()
                Column(Modifier.padding(16.dp)) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search") }, singleLine = true)
                    Button(onClick = {
                        scope.launch {
                            status = "Searching..."
                            songs = runCatching { ytm.search(query, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.song } }.getOrDefault(emptyList())
                            status = "${songs.size} songs"
                        }
                    }, Modifier.padding(vertical = 8.dp)) { Text("Search") }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    LazyColumn {
                        items(songs) { s ->
                            ListItem(
                                headlineContent = { Text(s.title) },
                                supportingContent = { Text(s.artistText) },
                                modifier = Modifier.clickable {
                                    scope.launch {
                                        status = "Finding ${s.title}..."
                                        val t0 = System.nanoTime()
                                        status = withContext(Dispatchers.IO) { runCatching { resolver.resolve(s.id) } }
                                            .fold({ "${s.title}: itag ${it.itag} ${it.codec} ${it.bitrate} kbps in ${(System.nanoTime() - t0) / 1_000_000} ms" }, { "Failed: $it" })
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

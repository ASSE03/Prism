package desktop.app

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption

/**
 * Ensures only one copy of Prism Desktop runs at a time.
 * The first instance holds a file lock in [dataDir] and listens on a loopback TCP port;
 * a second start detects the lock, sends "SHOW" to the first instance, and exits.
 */
object SingleInstance {
    private const val LOCK_FILE = "instance.lock"
    private const val PORT_FILE = "instance.port"
    private const val CMD_SHOW = "SHOW"

    sealed interface AcquireResult {
        class Primary(private val handle: PrimaryHandle) : AcquireResult, Closeable by handle {
            val port: Int get() = handle.port
        }

        data class Secondary(val notifiedPrimary: Boolean) : AcquireResult
    }

    class PrimaryHandle internal constructor(
        private val lock: FileLock,
        private val channel: FileChannel,
        private val server: ServerSocket,
        private val portFile: File,
        private val listenerThread: Thread,
    ) : Closeable {
        val port: Int get() = server.localPort

        override fun close() {
            runCatching { server.close() }
            runCatching { listenerThread.interrupt() }
            runCatching { portFile.delete() }
            runCatching { lock.release() }
            runCatching { channel.close() }
        }
    }

    fun defaultDataDir(): File {
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home", ".")
        return File(appData, "Prism").apply { mkdirs() }
    }

    fun acquire(
        dataDir: File = defaultDataDir(),
        onActivate: () -> Unit,
    ): AcquireResult {
        dataDir.mkdirs()
        val lockFile = File(dataDir, LOCK_FILE)
        val portFile = File(dataDir, PORT_FILE)

        val channel = FileChannel.open(
            lockFile.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        )
        val lock = runCatching { channel.tryLock() }.getOrNull()
        if (lock == null) {
            runCatching { channel.close() }
            val notified = notifyPrimary(portFile)
            return AcquireResult.Secondary(notifiedPrimary = notified)
        }

        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        portFile.writeText(server.localPort.toString())

        val thread = Thread({
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                client.use { sock ->
                    sock.soTimeout = 1000
                    val line = runCatching {
                        BufferedReader(InputStreamReader(sock.getInputStream())).readLine()
                    }.getOrNull()
                    if (line == CMD_SHOW) {
                        runCatching { onActivate() }
                    }
                }
            }
        }, "prism-single-instance").apply {
            isDaemon = true
            start()
        }

        return AcquireResult.Primary(PrimaryHandle(lock, channel, server, portFile, thread))
    }

    private fun notifyPrimary(portFile: File): Boolean {
        val port = runCatching { portFile.readText().trim().toInt() }.getOrNull() ?: return false
        if (port !in 1..65535) return false
        return runCatching {
            Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
                sock.soTimeout = 1500
                OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8).use { writer ->
                    writer.write("$CMD_SHOW\n")
                    writer.flush()
                }
            }
            true
        }.getOrDefault(false)
    }
}

package android.content

/**
 * Desktop stand-in for the few parts of Android's Context the shared engine touches (spike only). A real :core module
 * would take these as small interfaces instead (see .claude/plan-desktop.md).
 */
open class Context(val dataDir: java.io.File = java.io.File(System.getProperty("user.home"), ".prism-desktop-spike")) {
    open val applicationContext: Context get() = this
    open val cacheDir: java.io.File get() = java.io.File(dataDir, "cache").apply { mkdirs() }
    @Suppress("UNCHECKED_CAST")
    open fun <T> getSystemService(c: Class<T>): T? = when (c) {
        android.net.ConnectivityManager::class.java -> android.net.ConnectivityManager() as T
        else -> null
    }
    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences = MemoryPrefs()
    companion object { const val MODE_PRIVATE = 0 }
}

interface SharedPreferences {
    fun getString(key: String, def: String?): String?
    val all: Map<String, *>
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** Kept in memory for the spike; the real app would back it with a file. */
class MemoryPrefs : SharedPreferences {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun getString(key: String, def: String?) = map[key] ?: def
    override val all: Map<String, *> get() = HashMap(map)
    override fun edit() = object : SharedPreferences.Editor {
        override fun putString(key: String, value: String?) = apply { if (value == null) map.remove(key) else map[key] = value }
        override fun remove(key: String) = apply { map.remove(key) }
        override fun clear() = apply { map.clear() }
        override fun apply() {}
        override fun commit() = true
    }
}

package desktop.player

import com.prism.music.data.model.Song
import kotlin.random.Random

/** A song in the queue; [uid] tells two copies of the same song apart. */
class QueueEntry(val uid: Long, val song: Song)

/**
 * The queue and its play order, with the Android app's rules (HistoryShuffleOrder, Media3's next/previous):
 * - Shuffled, what's been heard stays behind the playing song, so Previous goes back to the song played last.
 * - Play next goes straight after the playing song in the play order; Add to queue goes at the end of it.
 * - Jumping to a song makes it the next one played (the songs passed over go behind), so Previous comes back.
 * - Dragging a song keeps its place in the play order.
 * - Repeat one replays a song when it ends by itself; Next and Previous still move on, as on Android.
 * - Repeat all wraps around both ways.
 * Not thread-safe: the player uses it on its own thread.
 */
class QueueModel(private val random: Random = Random.Default) {
    private val list = ArrayList<QueueEntry>()
    /** Queue indices in play order. */
    private var order = IntArray(0)
    private var uidSeq = 1L

    val entries: List<QueueEntry> get() = list
    val size get() = list.size
    var index = -1; private set
    var shuffle = false; private set
    var repeat = RepeatMode.OFF

    val current: QueueEntry? get() = list.getOrNull(index)
    fun indexOf(uid: Long) = list.indexOfFirst { it.uid == uid }
    /** The play order (queue indices), for saving and tests. */
    fun playOrder(): List<Int> = order.toList()

    private fun newEntries(songs: List<Song>) = songs.map { QueueEntry(uidSeq++, it) }

    fun set(songs: List<Song>, start: Int) {
        list.clear(); list += newEntries(songs)
        index = if (list.isEmpty()) -1 else start.coerceIn(0, list.size - 1)
        order = if (shuffle) shuffled(list.size, index) else IntArray(list.size) { it }
    }

    /** Restores a saved queue as it was, play order and all. */
    fun restore(songs: List<Song>, index: Int, shuffle: Boolean, order: List<Int>?) {
        list.clear(); list += newEntries(songs)
        this.index = if (list.isEmpty()) -1 else index.coerceIn(0, list.size - 1)
        this.shuffle = shuffle
        this.order = order?.takeIf { o -> o.size == list.size && o.toSet() == list.indices.toSet() }?.toIntArray()
            ?: if (shuffle) shuffled(list.size, this.index) else IntArray(list.size) { it }
    }

    fun setShuffle(on: Boolean) {
        if (on == shuffle) return
        shuffle = on
        // On: a new random order starting from the playing song. Off: the queue's own order.
        order = if (on) shuffled(list.size, index) else IntArray(list.size) { it }
    }

    private fun shuffled(count: Int, first: Int): IntArray {
        val rest = (0 until count).filter { it != first }.shuffled(random)
        return (if (first in 0 until count) listOf(first) + rest else rest).toIntArray()
    }

    private fun pos(i: Int) = order.indexOf(i)

    /**
     * The song after the playing one. [auto]: the song ended by itself (repeat one replays it); otherwise the listener
     * pressed Next (repeat one moves on, and stops at the end like repeat off, as Media3 does).
     */
    fun nextIndex(auto: Boolean): Int? {
        if (index < 0) return null
        if (auto && repeat == RepeatMode.ONE) return index
        val p = pos(index)
        if (p + 1 < order.size) return order[p + 1]
        return if (repeat == RepeatMode.ALL || (auto && repeat == RepeatMode.ONE)) order.firstOrNull() else null
    }

    fun previousIndex(): Int? {
        if (index < 0) return null
        val p = pos(index)
        if (p > 0) return order[p - 1]
        return if (repeat == RepeatMode.ALL) order.lastOrNull() else null
    }

    /** Moves to queue index [i] as the playing song, by Next/Previous or a song ending (the order stays). */
    fun moveTo(i: Int) { if (i in list.indices) index = i }

    /**
     * The listener picked queue index [i] to play now: shuffled, it becomes the song right after the playing one in the
     * play order, and the songs that were between them go behind it (heard, as far as the order is concerned).
     */
    fun skipTo(i: Int) {
        if (i !in list.indices) return
        if (shuffle && index >= 0 && i != index) {
            val l = order.toMutableList()
            val a = l.indexOf(index); val b = l.indexOf(i)
            if (b > a) {
                val passed = l.subList(a + 1, b).toList()
                val result = l.subList(0, a).toMutableList()
                result += passed; result += index; result += i
                result += l.subList(b + 1, l.size)
                order = result.toIntArray()
            } else {
                l.remove(i); l.add(l.indexOf(index) + 1, i)
                order = l.toIntArray()
            }
        }
        index = i
    }

    /** Play next: straight after the playing song, in the queue and in the play order. */
    fun insertNext(songs: List<Song>): List<QueueEntry> {
        val added = newEntries(songs)
        if (added.isEmpty()) return added
        val at = if (index < 0) list.size else index + 1
        insertAt(at, added) { posOfCurrent -> posOfCurrent + 1 }
        return added
    }

    /** Add to queue: at the end of the queue and of the play order. */
    fun add(songs: List<Song>): List<QueueEntry> {
        val added = newEntries(songs)
        if (added.isEmpty()) return added
        insertAt(list.size, added) { order.size }
        return added
    }

    private fun insertAt(at: Int, added: List<QueueEntry>, orderPos: (Int) -> Int) {
        val n = added.size
        list.addAll(at, added)
        val shifted = order.map { if (it >= at) it + n else it }.toMutableList()
        val newIdx = (at until at + n).toList()
        if (index >= at) index += n
        if (index < 0) index = at
        if (!shuffle) { order = IntArray(list.size) { it }; return }
        val curPos = shifted.indexOf(index).takeIf { it >= 0 }
        val p = if (curPos == null) shifted.size else orderPos(curPos).coerceAtMost(shifted.size)
        shifted.addAll(p, newIdx)
        order = shifted.toIntArray()
    }

    enum class Removed { NOT_PLAYING, PLAYING_MOVED_ON, PLAYING_WAS_LAST }

    /**
     * Takes queue index [i] out. If it was the playing song, the playing index moves to the song that follows it in the
     * play order (the player starts that one), or, when nothing follows, to the song before it (the player stops).
     */
    fun removeAt(i: Int): Removed {
        if (i !in list.indices) return Removed.NOT_PLAYING
        val wasCurrent = i == index
        val follow = if (wasCurrent) nextIndex(auto = false)?.takeIf { it != i } else null
        val before = if (wasCurrent && follow == null) previousIndex()?.takeIf { it != i } else null
        list.removeAt(i)
        order = order.filter { it != i }.map { if (it > i) it - 1 else it }.toIntArray()
        fun shift(x: Int) = if (x > i) x - 1 else x
        index = when {
            list.isEmpty() -> -1
            !wasCurrent -> shift(index)
            follow != null -> shift(follow)
            before != null -> shift(before)
            else -> i.coerceAtMost(list.size - 1)
        }
        return when {
            !wasCurrent -> Removed.NOT_PLAYING
            follow != null -> Removed.PLAYING_MOVED_ON
            else -> Removed.PLAYING_WAS_LAST
        }
    }

    /** Drags queue index [from] to [to]; the play order keeps each song's place. */
    fun move(from: Int, to: Int) {
        if (from !in list.indices || to !in list.indices || from == to) return
        val newIndexOf = IntArray(list.size)
        val q = list.indices.toMutableList()
        q.removeAt(from); q.add(to, from)
        for ((newI, old) in q.withIndex()) newIndexOf[old] = newI
        val e = list.removeAt(from); list.add(to, e)
        order = if (shuffle) order.map { newIndexOf[it] }.toIntArray() else IntArray(list.size) { it }
        if (index >= 0) index = newIndexOf[index]
    }
}

package io.github.noamcohen48.tap.bounds

import android.graphics.Rect
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

private const val MAX_TRACE_BYTES = 64 * 1024 * 1024
private const val MAX_NODES = 4096
private const val BASELINE_INTERVAL = 120

internal data class Node(
    val id: Int,
    val parent: Int,
    val index: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    fun json() = JSONArray().put(id).put(parent).put(index).put(left).put(top).put(right).put(bottom)
}

internal data class Sample(
    val seq: Int,
    val window: Int,
    val timeNs: Long,
    val epochMs: Long,
    val captureNs: Long,
    val screenX: Int,
    val screenY: Int,
    val rotation: Int,
    val nodes: List<Node>,
)

/** Main thread produces snapshots. This bounded writer computes diffs and owns the output file. */
internal class BoundsSession(private val directory: File, val id: String) {
    private val pending = ArrayBlockingQueue<Sample>(16)
    @Volatile private var seq = 0
    private var window = 0
    @Volatile private var stopping = false
    @Volatile private var failed = false

    init {
        Thread(::write, "tap-bounds-writer").apply { isDaemon = true }.start()
    }

    fun nextWindow(): Int = ++window

    fun nextSample(): Int? {
        if (failed || stopping) return null
        seq++
        return seq.takeIf { pending.remainingCapacity() > 0 }
    }

    fun offer(sample: Sample) {
        pending.offer(sample)
    }

    fun close() {
        stopping = true
    }

    private fun write() {
        val partial = File(directory, "$id.partial")
        val complete = File(directory, "$id.jsonl")
        try {
            check(!complete.exists() && partial.createNewFile()) { "bounds trace already exists" }
            partial.bufferedWriter().use { out ->
                out.appendLine("""{"format":"tap-bounds/1","type":"header"}""")
                var size = 64
                var previous = emptyMap<Int, Node>()
                var lastSeq = 0
                var written = 0
                var lastWindow = 0
                var truncated = false
                var dirty = true
                var flushedNs = System.nanoTime()
                while (!stopping || pending.isNotEmpty()) {
                    val sample = pending.poll(50, TimeUnit.MILLISECONDS)
                    val now = System.nanoTime()
                    if (dirty && now - flushedNs >= 50_000_000L) {
                        out.flush()
                        flushedNs = now
                        dirty = false
                    }
                    if (sample == null) continue
                    val current = sample.nodes.associateBy(Node::id)
                    val baseline = sample.seq != lastSeq + 1 || lastSeq == 0 ||
                        sample.window != lastWindow || sample.seq % BASELINE_INTERVAL == 0
                    val changed = if (baseline) sample.nodes else sample.nodes.filter { previous[it.id] != it }
                    val removed = if (baseline) emptyList() else previous.keys.filterNot(current::containsKey)
                    val record = JSONObject()
                        .put("type", "sample")
                        .put("seq", sample.seq)
                        .put("window", sample.window)
                        .put("preDrawMonotonicNs", sample.timeNs.toString())
                        .put("epochMs", sample.epochMs)
                        .put("captureNs", sample.captureNs)
                        .put("screenOrigin", JSONArray().put(sample.screenX).put(sample.screenY))
                        .put("rotation", sample.rotation)
                        .put("nodeLimitReached", sample.nodes.size == MAX_NODES)
                        .put("baseline", baseline)
                        .put("upsert", JSONArray(changed.map(Node::json)))
                        .put("remove", JSONArray(removed))
                        .toString()
                    // Records contain only ASCII numbers, punctuation and fixed keys.
                    size += record.length + 1
                    if (size > MAX_TRACE_BYTES - 256) {
                        truncated = true
                        failed = true
                        break
                    }
                    out.appendLine(record)
                    dirty = true
                    previous = current
                    lastSeq = sample.seq
                    written++
                    lastWindow = sample.window
                }
                out.appendLine("""{"type":"end","truncated":$truncated,"lastAttemptedSeq":$seq,"droppedSamples":${seq - written}}""")
            }
            check(partial.renameTo(complete)) { "could not finalize bounds trace" }
        } catch (error: Exception) {
            failed = true
            Log.w("TapBounds", "Could not write bounds trace", error)
        } finally {
            pending.clear()
        }
    }
}

internal class ViewCapture(private val root: View, private val session: BoundsSession) : ViewTreeObserver.OnPreDrawListener {
    private val observer = root.viewTreeObserver
    private val window = session.nextWindow()
    private val ids = WeakHashMap<View, Int>()
    private val rect = Rect()
    private val origin = IntArray(2)
    private var nextId = 0

    init {
        observer.addOnPreDrawListener(this)
        root.invalidate()
    }

    override fun onPreDraw(): Boolean {
        val seq = session.nextSample() ?: return true
        val started = System.nanoTime()
        val epoch = System.currentTimeMillis()
        val nodes = ArrayList<Node>()
        root.getLocationOnScreen(origin)
        collect(root, -1, 0, nodes)
        session.offer(Sample(seq, window, started, epoch, System.nanoTime() - started,
            origin[0], origin[1], root.display?.rotation ?: 0, nodes))
        return true
    }

    private fun collect(view: View, parent: Int, index: Int, nodes: MutableList<Node>) {
        if (nodes.size == MAX_NODES || view.visibility != View.VISIBLE || !view.getGlobalVisibleRect(rect)) return
        val id = ids.getOrPut(view) { nextId++ }
        nodes.add(Node(id, parent, index, rect.left, rect.top, rect.right, rect.bottom))
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collect(view.getChildAt(i), id, i, nodes)
        }
    }

    fun close() {
        (if (observer.isAlive) observer else root.viewTreeObserver).removeOnPreDrawListener(this)
    }
}

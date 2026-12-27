package io.github.noamcohen48.tap.driver

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** How one background read of the screen ended. */
internal sealed interface Read<out T> {
    /** [atMs]: when the read finished, so a delay computed from it is never too small. */
    data class Done<T>(
        val value: T,
        val atMs: Long,
    ) : Read<T>

    data class Failed(
        val error: Throwable,
    ) : Read<Nothing>

    data object TimedOut : Read<Nothing>

    /** An earlier capture's reads are still running: nothing was started. */
    data object Busy : Read<Nothing>
}

/**
 * Reads the screen on a thread of its own, one capture at a time. Accessibility reads of an app
 * that does not respond block for seconds each and cannot be interrupted; on the command executor
 * they would hold up every later command and in the end trip the watchdog. Here the caller waits
 * no longer than its budget, and a capture that asks while the hung read still runs is [Read.Busy].
 */
internal class ScreenReads(
    private val nowMs: () -> Long,
) {
    private val running = AtomicBoolean()

    /** No read is running; a parked driver must not hand its UiAutomation on while one is. */
    val idle: Boolean get() = !running.get()

    /** Starts [first] (when given) and then [second]; each is awaited on its own. */
    fun <A, B> start(
        first: (() -> A)?,
        second: () -> B,
    ): Pair<Pending<A>?, Pending<B>> {
        val pendingFirst = first?.let { Pending<A>() }
        val pendingSecond = Pending<B>()
        if (!running.compareAndSet(false, true)) {
            pendingFirst?.complete(Read.Busy)
            pendingSecond.complete(Read.Busy)
            return pendingFirst to pendingSecond
        }
        Thread({
            // Idle before the last result is out, so a capture right after this one is not refused.
            if (first != null) pendingFirst?.complete(read(first))
            val last = read(second)
            running.set(false)
            pendingSecond.complete(last)
        }, "tap-evidence").apply { isDaemon = true }.start()
        return pendingFirst to pendingSecond
    }

    private fun <T> read(block: () -> T): Read<T> =
        try {
            Read.Done(block(), nowMs())
        } catch (error: Throwable) {
            Read.Failed(error)
        }

    inner class Pending<T> internal constructor() {
        private val result = CompletableFuture<Read<T>>()

        internal fun complete(read: Read<T>) {
            result.complete(read)
        }

        /** The read, or [Read.TimedOut] once the clock passes [untilMs]. */
        fun await(untilMs: Long): Read<T> =
            try {
                result.get((untilMs - nowMs()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                Read.TimedOut
            }
    }
}

/** The app in front is not one of those whose screens are asked for. */
internal class OtherAppInFront(
    val packageName: String,
) : Exception("$packageName was in front")

/**
 * Asks which app is in front before the screen is read: with [packages], only their screens are, so
 * that another app costs one question. When [front] cannot tell, the screen is read.
 */
internal class FrontApp(
    private val packages: Collection<String>,
    private val front: () -> String?,
) {
    private val other by lazy {
        if (packages.isEmpty()) null else runCatching(front).getOrNull()?.takeIf { it.isNotEmpty() && it !in packages }
    }

    /** [read], which first asks once for all reads that go through here. */
    fun <T> guard(read: () -> T): () -> T = {
        other?.let { throw OtherAppInFront(it) }
        read()
    }

    /**
     * [read] for a picture, which does not say whose it is as a structured screen does: asked again right
     * before and right after it, and dropped unless one of [packages] was in front both times.
     */
    fun <T> guardPicture(read: () -> T): () -> T = {
        checkFront()
        read().also { checkFront() }
    }

    private fun checkFront() {
        if (packages.isEmpty()) return
        val now = runCatching(front).getOrNull()?.takeIf { it.isNotEmpty() } ?: error("The app in front is not known")
        if (now !in packages) throw OtherAppInFront(now)
    }
}

/** When the latest commands ended, so evidence can say how long after its command it was read. */
internal class CommandEnds(
    private val capacity: Int = 32,
) {
    private val ends = ArrayDeque<Pair<Long, Long>>()

    fun ended(
        requestId: Long,
        atMs: Long,
    ) {
        if (ends.size == capacity) ends.removeFirst()
        ends.addLast(requestId to atMs)
    }

    /** When [requestId] ended; null when it never ran here or too many have run since. */
    fun endOf(requestId: Long): Long? = ends.lastOrNull { it.first == requestId }?.second

    /** How many commands ended after [requestId] did. 0 when it is not known. */
    fun since(requestId: Long): Int {
        val index = ends.indexOfLast { it.first == requestId }
        return if (index < 0) 0 else ends.size - 1 - index
    }
}

/** Reads `dumpsys window windows` for windows that forbid capture. */
internal object SecureWindows {
    private val WINDOW = Regex("""^\s*Window #\d+ Window\{\S+ (?:u\d+ )?(.*?)\}:?""")
    private val FLAGS = Regex("""\bfl=(\S.*)$""")

    /** The names of the windows on screen that carry FLAG_SECURE, topmost first. */
    fun onScreen(dump: String): List<String> {
        val found = mutableListOf<String>()
        var name: String? = null
        var secure = false
        var shown = false

        fun close() {
            name?.let { if (secure && shown) found += it }
        }
        for (line in dump.lineSequence()) {
            WINDOW.find(line)?.let {
                close()
                name = it.groupValues[1]
                secure = false
                shown = false
            }
            if (name == null) continue
            FLAGS.find(line)?.let { secure = secure || isSecure(it.groupValues[1]) }
            if ("isOnScreen=true" in line) shown = true
        }
        close()
        return found
    }

    /** `fl=LAYOUT_IN_SCREEN SECURE …`, or `fl=#81812100` on the devices that print it in hex. */
    private fun isSecure(flags: String): Boolean =
        if (flags.startsWith("#")) {
            (flags.drop(1).takeWhile { it.isLetterOrDigit() }.toLongOrNull(16) ?: 0) and FLAG_SECURE != 0L
        } else {
            flags.split(' ').any { it == "SECURE" }
        }

    private const val FLAG_SECURE = 0x2000L
}

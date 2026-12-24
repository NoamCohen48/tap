package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.LearnedApp
import io.github.noamcohen48.tap.api.v1.SetLearningRequest
import io.github.noamcohen48.tap.daemon.storage.StoredLearnedApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Adds to the saved maps of the [apps] that are being learned what the connections did with them
 * (`.docs/learn-app-maps.md`). It reads the kept history like any reader and never runs on a call:
 * whatever goes wrong here is [StoredLearnedApp.getStopped] and a line in the [log], nothing else.
 *
 * History keeps an hour or less, so a session is added while it runs too: every [Timing.everyMs].
 */
internal class AppLearner(
    val apps: LearnedApps,
    private val maps: SavedMaps,
    /** The connections' histories with entries since a time. */
    private val sources: (sinceMs: Long) -> List<String>,
    private val log: (String) -> Unit,
    private val timing: Timing = Timing(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** When to add: [settleMs] after a session ended, so that the next ones that end are added with it. */
    class Timing(
        val everyMs: Long = 5 * 60_000,
        val settleMs: Long = 5_000,
        /** How many times longer than a pass took it rests, at most [everyMs]. */
        val rest: Int = 10,
    )

    private val ended = Channel<Unit>(Channel.CONFLATED)

    /** One pass at a time, and none while an app is switched on or off. */
    private val one = Mutex()

    /** A device was detached, so what was done on it is complete. */
    fun sessionEnded() {
        ended.trySend(Unit)
    }

    /** Adds now, for what an earlier daemon left, and then as sessions run and end; never returns. */
    suspend fun run() {
        while (true) {
            val started = System.nanoTime()
            pass()
            // However large a map is, drawing it again and again must not keep the machine busy.
            delay(((System.nanoTime() - started) / 1_000_000 * timing.rest).coerceAtMost(timing.everyMs))
            withTimeoutOrNull(timing.everyMs) {
                ended.receive()
                delay(timing.settleMs)
            }
        }
    }

    /** Adds what was done since the last time. */
    suspend fun pass() = one.withLock { for (app in apps.list()) learn(app) }

    private suspend fun learn(app: StoredLearnedApp) {
        try {
            // What an earlier pass could not do for want of room comes first.
            if (app.stopped.isNotEmpty()) maps.makeRoom(app.mapName)
            val started = now()
            // A screen is kept a moment after its call: the last ones may have come behind the last pass.
            val from = maxOf(app.sinceMs, app.throughMs - OVERLAP_MS)
            val sources = sources(from)
            if (sources.isNotEmpty()) {
                val added = maps.learn(app.mapName, app.packageName, sources, from, app.sinceMs, app.pictures)
                update(app) {
                    setThroughMs(started)
                    if (added > 0) setLastAddedAtMs(started)
                }
                if (added > 0) maps.makeRoom(app.mapName)
            }
            if (app.stopped.isNotEmpty()) {
                update(app) { clearStopped() }
                log("learning ${app.packageName} again")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val reason = error.message ?: error.toString()
            if (reason == apps.find(app.packageName)?.stopped) return
            log("stopped learning ${app.packageName}: $reason")
            runCatching { update(app) { setStopped(reason) } }
        }
    }

    private suspend fun update(
        app: StoredLearnedApp,
        change: StoredLearnedApp.Builder.() -> Unit,
    ) = withContext(Dispatchers.IO) { apps.update(app, change) }

    /** Null when the app is not learned any more. */
    suspend fun set(request: SetLearningRequest): LearnedApp? {
        val name = request.packageName
        require(PACKAGE.matches(name)) { "package_name must be an app's package name" }
        if (!request.on) {
            withContext(Dispatchers.IO) { apps.remove(name) }
            // Captured no more by now; when this returns, nothing is being added either.
            one.withLock { }
            return null
        }
        val map = request.mapName.ifEmpty { apps.find(name)?.mapName ?: name }
        maps.checkLearning(map, name)
        one.withLock {
            apps.list().firstOrNull { it.mapName == map && it.packageName != name }?.let {
                throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "Map $map is where ${it.packageName} is learned: learn into another one")
            }
            val old = apps.find(name)
            val app =
                (old?.takeIf { it.mapName == map }?.toBuilder() ?: StoredLearnedApp.newBuilder().setSinceMs(now()))
                    .setPackageName(name)
                    .setMapName(map)
                    .setPictures(!request.hasPictures() || request.pictures)
                    .clearStopped()
            withContext(Dispatchers.IO) { apps.put(app.build()) }
        }
        return apps.find(name)?.let { describe(it) }
    }

    /** Stops learning into map [mapName], for good; when this returns nothing is being added. */
    suspend fun forgetMap(mapName: String) {
        apps.list().filter { it.mapName == mapName }.forEach { withContext(Dispatchers.IO) { apps.remove(it.packageName) } }
        one.withLock { }
    }

    suspend fun list(): List<LearnedApp> = apps.list().map { describe(it) }

    private suspend fun describe(app: StoredLearnedApp): LearnedApp =
        LearnedApp
            .newBuilder()
            .setPackageName(app.packageName)
            .setMapName(app.mapName)
            .setPictures(app.pictures)
            .setSinceMs(app.sinceMs)
            .setVisits(maps.learnedVisits(app.mapName))
            .setStopped(app.stopped)
            .apply { if (app.lastAddedAtMs > 0) setLastAddedAtMs(app.lastAddedAtMs) }
            .build()

    private companion object {
        const val OVERLAP_MS = 2 * 60_000L
        val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_.]{0,255}")
    }
}

package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.ReadHistoryRequest
import io.github.noamcohen48.tap.api.v1.ReadHistoryResponse

/** Reads history selections page by page. */
internal class AppMapReader(
    private val history: suspend (ReadHistoryRequest) -> ReadHistoryResponse,
    /** The structured screen kept under an evidence id, null when it is not kept. */
    private val content: (evidenceId: String) -> EvidenceScreen?,
    private val maxVisits: Int = MapFeed.MAX_VISITS,
) {
    /** The map of [packageName], or of the selection's main app when it is empty; holds one screen at a time. */
    suspend fun map(
        selection: HistorySelection,
        packageName: String,
    ): AppMap {
        val app = packageName.ifEmpty { mainPackage(selection) } ?: return AppMap.newBuilder().setLookRule(ScreenLook.RULE).build()
        val builder = AppMapBuilder(app)
        val feed = MapFeed(builder, app, maxVisits)
        val issues = read(selection) { entry -> feed.take(entry) { MapFeed.kept(entry)?.let { content(it.evidenceId) } } }
        feed.end()
        issues.forEach(builder::issue)
        return builder.build()
    }

    /** Gives the steps of [selection] to [side], only those of [version] unless it is empty. */
    suspend fun replay(
        selection: HistorySelection,
        packageName: String,
        version: String,
        side: MapComparison.Side,
    ) {
        val devices = if (version.isEmpty()) null else map(selection, packageName).ofVersion(version)
        read(selection) { entry ->
            if (devices != null && MapSteps.device(entry) !in devices) return@read true
            side.take(entry) { MapFeed.kept(entry)?.let { content(it.evidenceId) } }
        }.forEach(side::issue)
    }

    /**
     * The map of a selection that is still growing. Each [update] reads only what was added since, so
     * a client can ask after every step.
     */
    inner class Following(
        private val selection: HistorySelection,
        packageName: String,
    ) {
        private val builder = AppMapBuilder(packageName)
        private val feed = MapFeed(builder, packageName, maxVisits)
        private var newestMs = 0L

        /** The entries received at [newestMs], which the next read returns again. */
        private val newest = HashSet<Pair<String, Long>>()

        suspend fun update(): AppMapBuilder {
            read(selection, newestMs) { entry ->
                val key = entry.sourceId to entry.sequence
                if (entry.receivedAtMs > newestMs) {
                    newestMs = entry.receivedAtMs
                    newest.clear()
                }
                if (newest.add(key)) feed.take(entry) { MapFeed.kept(entry)?.let { content(it.evidenceId) } } else true
            }
            return builder
        }
    }

    /** The app the selection launched most often, else the one seen most often, else null. */
    suspend fun mainPackage(selection: HistorySelection): String? {
        val launched = HashMap<String, Int>()
        val seen = HashMap<String, Int>()
        read(selection) { entry ->
            if (entry.hasCall()) AppMapBuilder.launched(entry.call)?.let { launched.merge(it, 1, Int::plus) }
            MapFeed.kept(entry)?.packageName?.takeIf { it.isNotEmpty() }?.let { seen.merge(it, 1, Int::plus) }
            true
        }
        return (launched.ifEmpty { seen }).maxByOrNull { it.value }?.key
    }

    /** Every entry in time order until [take] returns false; returns what is missing. */
    suspend fun read(
        selection: HistorySelection,
        fromTimeMs: Long = 0,
        take: suspend (HistoryEntry) -> Boolean,
    ): List<HistoryIssue> {
        val issues = LinkedHashSet<HistoryIssue>()
        var request =
            ReadHistoryRequest
                .newBuilder()
                .setSelection(selection)
                .setIncludeLearning(true)
                .apply { if (fromTimeMs > 0) setFromTimeMs(fromTimeMs) }
                .setLimit(PAGE)
                .build()
        while (true) {
            val page = history(request)
            issues += page.issuesList
            for (entry in page.entriesList) if (!take(entry)) return issues.toList()
            if (page.page.nextCursor.isEmpty()) return issues.toList()
            request =
                ReadHistoryRequest
                    .newBuilder()
                    .setCursor(page.page.nextCursor)
                    .setLimit(PAGE)
                    .build()
        }
    }

    private companion object {
        const val PAGE = 1000
    }
}

/** The paths that show [version] of the app, given by its name or its code. */
internal fun AppMap.ofVersion(version: String): Set<String> {
    val shown = lanesList.filter { it.visitsCount > 0 }
    val lanes = shown.filter { it.hasAppVersion() && (it.appVersion.name == version || it.appVersion.code.toString() == version) }
    if (lanes.isEmpty()) {
        val known = shown.filter { it.hasAppVersion() }.map { "${it.appVersion.name} (${it.appVersion.code})" }.distinct()
        val others = if (known.isEmpty()) "it was not recorded" else "there are ${known.joinToString(", ")}"
        throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "No path is of version $version of $packageName: $others")
    }
    return lanes.mapTo(HashSet()) { it.id }
}

package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.AppVersion
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapArrow
import io.github.noamcohen48.tap.api.v1.MapEdit
import io.github.noamcohen48.tap.api.v1.MapExit
import io.github.noamcohen48.tap.api.v1.MapLane
import io.github.noamcohen48.tap.api.v1.MapLook
import io.github.noamcohen48.tap.api.v1.MapPassage
import io.github.noamcohen48.tap.api.v1.MapScreen
import io.github.noamcohen48.tap.api.v1.MapVisit
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.api.v1.UnopenedControl
import io.github.noamcohen48.tap.api.v1.UnopenedReason
import io.github.noamcohen48.tap.daemon.core.historyIssue
import io.github.noamcohen48.tap.daemon.storage.StoredCrawl
import io.github.noamcohen48.tap.daemon.storage.StoredMapEdit
import io.github.noamcohen48.tap.daemon.storage.StoredMapLane
import io.github.noamcohen48.tap.protocol.ActionLog
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.op

/**
 * One step of a session as history kept it: the [call], and the [screen] as it was just before.
 * A screen without a call is one kept when capture ended.
 */
internal class LaneStep(
    val call: LoggedEvent?,
    val screen: StepScreen?,
)

/**
 * Draws one app's map from the steps of one or more sessions, lane by lane. The screen before a
 * step is also what the step before it led to, so an arrow joins two consecutive kept screens.
 *
 * While steps are added, [ScreenCards] says which screen each one is. [build] then applies the
 * corrections of a person ([edits]) to that, so an edit never changes how later steps are read.
 * [seen] is told of every screen of the app. [stored] says how a saved map keeps each path.
 */
internal class AppMapBuilder(
    private val packageName: String,
    private val edits: List<StoredMapEdit> = emptyList(),
    private val crawls: List<StoredCrawl> = emptyList(),
    private val stored: Map<String, StoredMapLane> = emptyMap(),
    private val seen: (StepScreen, ScreenLook) -> Unit = { _, _ -> },
) {
    private val cards = ScreenCards()
    private val lanes = mutableListOf<Lane>()
    private val issues = mutableListOf<HistoryIssue>()
    private val transitions = mutableListOf<Transition>()
    private val exits = mutableListOf<Exit>()

    /** Where each kept screen was placed, for the edits that name it. */
    private val places = HashMap<String, Place>()

    /** The first screen of each look in each language: later ones are told apart by them. */
    private val firsts = LinkedHashMap<Pair<Place, String>, String>()

    /** From visit [visit] of lane [laneId] the path left the app, to [packageName]. */
    private class Exit(
        val from: Place,
        val packageName: String,
        val laneId: String,
        val visit: Int,
    )

    /** Two consecutive kept screens; [from] null = outside the app. [visit] is the one it leads to. */
    private class Transition(
        val from: Place?,
        val to: Place,
        val action: MapAction?,
        val through: String,
        val passage: MapPassage,
        val visit: Int,
    )

    private data class ArrowKey(
        val from: Screen?,
        val to: Screen,
        val action: MapAction?,
        val through: String,
    )

    private class Move(
        val action: MapAction,
        val callSeq: Long,
        val control: String,
        val uncertain: Boolean,
    )

    fun lane(
        id: String,
        connectionId: String,
        serial: String,
        startedAtMs: Long,
    ): Lane =
        Lane(
            MapLane
                .newBuilder()
                .setId(id)
                .setConnectionId(connectionId)
                .setSerial(serial)
                .setStartedAtMs(stored[id]?.startedAtMs?.takeIf { it > 0 } ?: startedAtMs)
                .setCrawled(crawls.any { id in it.attachedDeviceIdsList })
                .setLearned(stored[id]?.learned ?: false),
        ).also(lanes::add)

    fun issue(issue: HistoryIssue) {
        issues += issue
    }

    /** Where a screen that is not a step of the map belongs. [screenId] is null when it is new. */
    class Located(
        val look: String,
        val screenId: String?,
    )

    /** Which screen of the map [screen] is, or null when it does not show the app. */
    fun locate(screen: StepScreen): Located? {
        val look = ScreenLook.of(screen, packageName) ?: return null
        val card = cards.find(look, null, "") ?: return Located(look.hash, null)
        val seen = look.hash.takeIf { it in card.looks } ?: card.looks.keys.first()
        return Located(look.hash, screens().getValue(Place(card.index, seen)).id)
    }

    /** The id of the next screen that is new, without edits. */
    val nextScreenId: String get() = id(cards.cards.size)

    /** The path of one attached device. Add its steps in order. */
    inner class Lane(
        private val lane: MapLane.Builder,
    ) {
        private var at: Place? = null
        private var pending: Move? = null
        private var through = ""

        /** The app's own languages, set by the session; empty when it follows the device. */
        private var appLocales = ""
        private var kept = 0
        private var missing = 0
        private var cut = false
        private val visits = mutableListOf<Pair<Place, MapVisit>>()

        /** Steps were left out here: what comes next does not follow from what came before. */
        fun cut() {
            leave()
            cut = true
        }

        fun version(version: AppVersion) {
            if (!lane.hasAppVersion()) lane.appVersion = version
        }

        fun add(step: LaneStep) {
            val call = step.call
            if (step.screen != null && ScreenLook.isBlank(step.screen, packageName)) {
                kept++
                // Not a screen of the app yet. An input made now may have reached the one that came next.
                if (call != null && call.hasCommand()) {
                    if (call.command.isMutation && sent(call)) leave()
                    return
                }
            } else if (step.screen != null) {
                kept++
                observe(step.screen, call)
            } else if (call != null && call.hasCommand() && call.command.isMutation && sent(call)) {
                // The path is broken here: what this step led to cannot be told from what came before.
                missing++
                leave()
                return
            }
            if (call != null) act(call, step.screen)
        }

        private fun observe(
            screen: StepScreen,
            call: LoggedEvent?,
        ) {
            val look = ScreenLook.of(screen, packageName)
            val from = at
            if (look == null) {
                val outside = ScreenLook.frontPackage(screen) ?: return
                if (through.isEmpty()) {
                    through = outside
                    if (from != null) exits += Exit(from, outside, lane.id, visits.lastIndex)
                }
                return
            }
            val move = pending
            val opener = if (from != null && move != null && through.isEmpty()) Opener(from.card, move.action.operation, move.control) else null
            val language = appLocales.ifEmpty { screen.locales }
            val place = Place(cards.place(look, opener, language, screen).index, look.hash)
            places[screen.evidenceId] = place
            firsts.putIfAbsent(place to language, screen.evidenceId)
            seen(screen, look)
            if (from != null || move != null) {
                val passage =
                    MapPassage
                        .newBuilder()
                        .setLaneId(lane.id)
                        .setCallSeq(move?.callSeq ?: 0)
                        .setUncertain(move?.uncertain ?: false)
                        .build()
                transitions += Transition(from, place, move?.action, through, passage, visits.size)
            }
            visits += place to visit(look, screen, call)
            cut = false
            at = place
            pending = null
            through = ""
        }

        private fun visit(
            look: ScreenLook,
            screen: StepScreen,
            call: LoggedEvent?,
        ): MapVisit =
            MapVisit
                .newBuilder()
                .setLook(look.hash)
                .setEvidenceId(screen.evidenceId)
                .setDisplayWidth(screen.width)
                .setDisplayHeight(screen.height)
                .setLocales(screen.locales)
                .setNightMode(screen.nightMode)
                .setFontScale(screen.fontScale)
                .setAfterCut(cut)
                .apply {
                    if (call != null) setCallSeq(call.seq).setAction(action(call, screen))
                    screen.target?.let(::setTarget)
                    screen.touchX?.let(::setTouchX)
                    screen.touchY?.let(::setTouchY)
                }.build()

        private fun act(
            call: LoggedEvent,
            screen: StepScreen?,
        ) {
            when {
                call.hasApp() -> {
                    appCall(call)
                }

                call.hasDevice() -> {
                    if (call.device.operation == "start_intent_activity") start(call)
                }

                // Outside the app the way out stays the action that left it, not the tap on "Allow".
                call.command.isMutation && through.isEmpty() -> {
                    pending = if (sent(call)) move(call, screen) else null
                }
            }
        }

        private fun appCall(call: LoggedEvent) {
            val ours = call.app.packageName == packageName
            when (call.app.operation) {
                "launch", "cold_launch", "open_link" -> {
                    // A link may not say whose it is.
                    if (ours || call.app.operation == "open_link") start(call) else leave()
                }

                "force_stop", "clear_data", "install", "uninstall", "revoke_permission" -> {
                    if (ours) leave()
                }

                "set_locales" -> {
                    if (ours) appLocales = call.app.localesList.joinToString(",")
                }
            }
        }

        /** Whatever was on the screen, [call] starts a new path. */
        private fun start(call: LoggedEvent) {
            leave()
            if (!call.hasFailure() || call.indeterminate) pending = move(call, null)
        }

        private fun leave() {
            at = null
            pending = null
            through = ""
        }

        private fun move(
            call: LoggedEvent,
            screen: StepScreen?,
        ) = Move(
            action(call, screen),
            call.seq,
            screen?.let { control(it) } ?: "",
            call.indeterminate || call.evidence.inputOutcome == InputOutcome.INPUT_OUTCOME_UNKNOWN,
        )

        /** The finished lane, given the id of the screen at each place. */
        fun build(screenId: (Place) -> String): MapLane {
            if (missing > 0) {
                val message =
                    if (kept == 0) {
                        "device ${lane.serial}: its steps were run without keeping screens, so they are not on the map"
                    } else {
                        "device ${lane.serial}: the path is broken at steps without a screen ($missing)"
                    }
                issue(historyIssue(lane.connectionId, HistoryIssueKind.HISTORY_ISSUE_KIND_INCOMPLETE, message))
            }
            return lane
                .clearVisits()
                .addAllVisits(visits.map { (place, visit) -> visit.toBuilder().setScreenId(screenId(place)).build() })
                .build()
        }
    }

    /** A screen of the finished map. */
    private class Screen(
        val id: String,
        val smallWindow: Boolean,
        val looks: List<Card.LookSeen>,
        val name: String?,
        val hidden: Boolean,
    ) {
        val title: String?
            get() =
                looks
                    .flatMap { look -> look.titles.entries.map { it.key to it.value } }
                    .groupBy({ it.first }, { it.second })
                    .maxByOrNull { it.value.sum() }
                    ?.key
    }

    fun build(): AppMap {
        val screens = screens()
        val all = screens.values.distinct()
        val arrows = LinkedHashMap<ArrowKey, MutableList<MapPassage>>()
        for (step in transitions) {
            val from = step.from?.let(screens::getValue)
            val to = screens.getValue(step.to)
            if (from !== to) arrows.getOrPut(ArrowKey(from, to, step.action, step.through), ::mutableListOf) += step.passage
        }
        val drawn = lanes.map { lane -> lane.build { screens.getValue(it).id } }
        val names = names(all)
        val left = exits.groupBy({ screens.getValue(it.from) }, { it.packageName })
        val unopened = unopened(screens, drawn, arrows)
        return AppMap
            .newBuilder()
            .setPackageName(packageName)
            .setLookRule(ScreenLook.RULE)
            .addAllScreens(
                all.map { screen ->
                    MapScreen
                        .newBuilder()
                        .setId(screen.id)
                        .setName(names.getValue(screen))
                        .setSmallWindow(screen.smallWindow)
                        .setOverScreenId(host(screen, arrows)?.id ?: "")
                        .setHidden(screen.hidden)
                        .addAllUnopened(unopened[screen].orEmpty())
                        .addAllLooks(
                            screen.looks.sortedByDescending { it.visits }.map { look ->
                                MapLook
                                    .newBuilder()
                                    .setLook(look.hash)
                                    .setVisits(look.visits)
                                    .setEvidenceId(look.evidenceId)
                                    .build()
                            },
                        ).addAllExits(
                            left[screen].orEmpty().groupingBy { it }.eachCount().map { (name, times) ->
                                MapExit
                                    .newBuilder()
                                    .setPackageName(name)
                                    .setTimes(times)
                                    .build()
                            },
                        ).build()
                },
            ).addAllArrows(
                arrows.map { (key, passages) ->
                    MapArrow
                        .newBuilder()
                        .setFromScreenId(key.from?.id ?: "")
                        .setToScreenId(key.to.id)
                        .setThroughPackage(key.through)
                        .addAllPassages(passages)
                        .apply { key.action?.let(::setAction) }
                        .build()
                },
            ).addAllLanes(drawn)
            .addAllIssues(issues)
            .addAllEdits(edits.map { MapEdit.newBuilder().setId(it.id).setAtMs(it.atMs).setSummary(it.summary).build() })
            .build()
    }

    /** How visit [visit] of lane [laneId] was reached: from the visit before it, or from outside, where [from] is empty. */
    class Walk(
        val laneId: String,
        val visit: Int,
        val from: String,
        val to: String,
        val action: MapAction?,
        val through: String,
        val uncertain: Boolean,
    )

    /** Every way that was taken, in the order it was, with the screens' ids after the edits. */
    fun walks(): List<Walk> {
        val screens = screens()
        return transitions.map {
            val from = it.from?.let(screens::getValue)?.id.orEmpty()
            Walk(it.passage.laneId, it.visit, from, screens.getValue(it.to).id, it.action, it.through, it.passage.uncertain)
        }
    }

    /** Where the rule placed the screen of step [evidenceId], whatever a person corrected. */
    fun placeOf(evidenceId: String): Place? = places[evidenceId]

    /** The steps without which others might be placed elsewhere. */
    fun founders(): Collection<String> = firsts.values

    /** The visits from which the paths left the app, each with the app they went to, by lane. */
    fun exits(): List<Triple<String, Int, String>> = exits.map { Triple(it.laneId, it.visit, it.packageName) }

    /**
     * For each screen, what the newest crawl that came there says: an older one may be out of date.
     * What somebody opened since is left out, and so is a value somebody gave since, by the name the
     * control and the action share.
     */
    private fun unopened(
        screens: Map<Place, Screen>,
        drawn: List<MapLane>,
        arrows: Map<ArrowKey, List<MapPassage>>,
    ): Map<Screen, List<UnopenedControl>> {
        val started = drawn.associate { it.id to it.startedAtMs }

        fun doneSince(
            crawl: StoredCrawl,
            screen: Screen,
            left: UnopenedControl,
        ): Boolean {
            val end = crawl.attachedDeviceIdsList.maxOfOrNull { started[it] ?: 0 } ?: return false

            fun MapAction?.isOnIt() = this?.target.equals(left.control, ignoreCase = true)
            val opened =
                arrows.any { (arrow, passages) ->
                    arrow.from === screen && arrow.action.isOnIt() && passages.any { (started[it.laneId] ?: 0) > end }
                }
            // A field leads nowhere itself.
            return opened ||
                left.reason == UnopenedReason.UNOPENED_REASON_NEEDS_INPUT &&
                drawn.any { lane -> lane.startedAtMs > end && lane.visitsList.any { it.screenId == screen.id && it.action.isOnIt() } }
        }
        val newest = HashMap<String, StoredCrawl>()
        for (crawl in crawls) {
            drawn.filter { it.id in crawl.attachedDeviceIdsList }.flatMap { it.visitsList }.forEach { newest[it.screenId] = crawl }
        }
        return screens.values.distinct().associateWith { screen ->
            val crawl = newest[screen.id] ?: return@associateWith emptyList()
            crawl.unopenedList.filter { places[it.evidenceId]?.let(screens::get) === screen && !doneSince(crawl, screen, it) }
        }
    }

    /** The looks that are one screen so far, while [screens] applies the edits. */
    private class Group(
        val places: MutableSet<Place>,
        var name: String? = null,
        var hidden: Boolean = false,
    )

    /**
     * The screens after the edits, by the place of each look, in the order they were first seen. An
     * edit whose step the rule places elsewhere than when it was made applies where the step is now.
     */
    private fun screens(): Map<Place, Screen> {
        val order = cards.cards.flatMap { card -> card.looks.keys.map { Place(card.index, it) } }.withIndex().associate { it.value to it.index }
        val groups = HashMap<Place, Group>()
        for ((_, places) in order.keys.groupBy { it.card }) {
            val group = Group(places.toMutableSet())
            places.forEach { groups[it] = group }
        }

        fun group(evidenceId: String): Group? = places[evidenceId]?.let(groups::get)
        for (edit in edits) {
            when (edit.changeCase) {
                StoredMapEdit.ChangeCase.MERGE -> {
                    val same = edit.merge.evidenceIdsList.mapNotNull(::group).distinct().sortedBy { group -> group.places.minOf(order::getValue) }
                    val into = same.firstOrNull() ?: continue
                    for (other in same.drop(1)) {
                        into.places += other.places
                        into.name = into.name ?: other.name
                        into.hidden = into.hidden || other.hidden
                        other.places.forEach { groups[it] = into }
                    }
                }

                StoredMapEdit.ChangeCase.SEPARATE_EVIDENCE_ID -> {
                    val place = places[edit.separateEvidenceId] ?: continue
                    val from = groups.getValue(place)
                    if (from.places.size > 1) {
                        from.places -= place
                        groups[place] = Group(mutableSetOf(place))
                    }
                }

                StoredMapEdit.ChangeCase.RENAME -> {
                    group(edit.rename.evidenceId)?.name = edit.rename.name
                }

                StoredMapEdit.ChangeCase.HIDE_EVIDENCE_ID -> {
                    group(edit.hideEvidenceId)?.hidden = true
                }

                else -> {}
            }
        }
        val ids = HashSet<String>()
        val screens = LinkedHashMap<Group, Screen>()
        for (place in order.keys) {
            screens.getOrPut(groups.getValue(place)) {
                val group = groups.getValue(place)
                val card = cards.cards[place.card]
                // The rest of a card that was split says which of its looks it begins with.
                val id = id(card.index).takeIf(ids::add) ?: "${id(card.index)}.${card.looks.keys.indexOf(place.look) + 1}"
                val looks = group.places.sortedBy(order::getValue).map { cards.cards[it.card].looks.getValue(it.look) }
                Screen(id, card.smallWindow, looks, group.name, group.hidden)
            }
        }
        return order.keys.associateWith { screens.getValue(groups.getValue(it)) }
    }

    /** The whole screen a small window is opened from most often, through other small windows. */
    private fun host(
        screen: Screen,
        arrows: Map<ArrowKey, List<MapPassage>>,
    ): Screen? {
        var current = screen
        val seen = hashSetOf(screen)
        while (current.smallWindow) {
            current =
                arrows.entries
                    .filter { (key, _) -> key.to === current && key.from != null && key.from !in seen }
                    .groupBy({ it.key.from!! }, { it.value.size })
                    .maxByOrNull { it.value.sum() }
                    ?.key ?: return null
            seen += current
        }
        return current.takeIf { it !== screen }
    }

    /** What a person called a screen is used as it is; a suggestion that is taken gets a number. */
    private fun names(screens: List<Screen>): Map<Screen, String> {
        val used = screens.mapNotNull { it.name }.toHashSet()
        return screens.associateWith { screen ->
            screen.name ?: run {
                val name = screen.title ?: "Screen ${screens.indexOf(screen) + 1}"
                val free = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }.first { it !in used }
                free.also(used::add)
            }
        }
    }

    companion object {
        private const val BACK = 4

        private fun id(card: Int) = "s${card + 1}"

        /** Whether the device may have received the input: only a certain "not sent" says no. */
        private fun sent(call: LoggedEvent): Boolean = call.evidence.inputOutcome != InputOutcome.INPUT_OUTCOME_NOT_SENT

        /** The app [call] launches, or null when it is another call. */
        fun launched(call: LoggedEvent): String? =
            call.app.packageName.takeIf { call.hasApp() && call.app.operation in setOf("launch", "cold_launch") && it.isNotEmpty() }

        internal fun action(
            call: LoggedEvent,
            screen: StepScreen?,
        ): MapAction {
            val action = MapAction.newBuilder()
            when {
                call.hasApp() -> action.setOperation(call.app.operation).setTarget(call.app.packageName)
                call.hasDevice() -> action.setOperation(call.device.operation)
                else -> action.setOperation(call.command.op).setTarget(target(call.command, screen))
            }
            return action.build()
        }

        /** What a person would call the element: its text, else a text inside it, else its resource name, else the selector. */
        private fun target(
            command: Command,
            screen: StepScreen?,
        ): String {
            if (command.hasPressKey()) return if (command.pressKey.keyCode == BACK) "Back" else ActionLog.target(command)
            val node = screen?.let(::targetNode) ?: return ActionLog.target(command)
            val inside = screen.nodes.dropWhile { it !== node }.drop(1).takeWhile { it.windowIndex == node.windowIndex && it.depth > node.depth }
            // A field's own text is what someone typed.
            val field = ScreenLook.editable(node) || command.hasSetText() || command.hasTypeText() || command.hasClearText()
            val named = if (field) node.hint else ScreenLook.textOf(node)
            return (
                named?.ifBlank { null }
                    ?: inside.filterNot(ScreenLook::editable).firstNotNullOfOrNull(ScreenLook::textOf)
                    ?: node.resourceName.ifEmpty { null }?.let { it.substringAfter(":id/") }
                    ?: ActionLog.target(command)
            ).take(ActionLog.MAX_TARGET_CHARS)
        }

        /** The control's place in the app, which another language does not change. */
        private fun control(screen: StepScreen): String {
            val node = targetNode(screen) ?: return ""
            return node.resourceName.ifEmpty { "${node.windowIndex}/${screen.nodes.filter { it.windowIndex == node.windowIndex }.indexOf(node)}" }
        }

        private fun targetNode(screen: StepScreen): ScreenNode? {
            val bounds: Bounds = screen.target ?: return null
            val matches = screen.nodes.filter { it.bounds == bounds }
            return matches.firstOrNull { it.interactive } ?: matches.lastOrNull()
        }
    }
}

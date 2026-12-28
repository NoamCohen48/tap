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
import io.github.noamcohen48.tap.api.v1.MapSignKind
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

    /** The attached device of each lane, by the lane's id. */
    private val devices = HashMap<String, String>()
    private val issues = mutableListOf<HistoryIssue>()
    private val transitions = mutableListOf<Transition>()
    private val exits = mutableListOf<Exit>()
    private val states = mutableListOf<StateSeen>()
    private val tries = mutableListOf<Pair<Place?, Try>>()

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
        /** The field it typed into. */
        val typed: String?,
    )

    /** One time [action] was made on [screenId], empty = from outside the app, with values in the fields [filled]. */
    internal class Try(
        val screenId: String,
        val action: MapAction,
        val filled: List<String>,
        val passage: MapPassage,
    )

    /** Every action whose effect was seen, whether it led to a state or not. */
    fun tries(): List<Try> {
        val screens = screens()
        return tries.map { (from, made) -> Try(from?.let(screens::getValue)?.id.orEmpty(), made.action, made.filled, made.passage) }
    }

    /** The screen a lane is on. */
    private class At(
        val card: Card,
        val look: ScreenLook,
        val facts: ScreenFacts,
        val place: Place = Place(card.index, look.hash),
    )

    /** What a screen said that was kept between an input and the next. */
    private class Said(
        val at: At,
        val screen: StepScreen,
        val signs: List<Sign>,
    )

    /** The path of [device], whose id is [id] unless the map has two of them. */
    fun lane(
        id: String,
        connectionId: String,
        serial: String,
        startedAtMs: Long,
        device: String = id,
    ): Lane {
        devices[id] = device
        return Lane(
            MapLane
                .newBuilder()
                .setId(id)
                .setConnectionId(connectionId)
                .setSerial(serial)
                .setStartedAtMs(stored[id]?.startedAtMs?.takeIf { it > 0 } ?: startedAtMs)
                .setCrawled(crawls.any { device in it.attachedDeviceIdsList })
                .setLearned(stored[id]?.learned ?: false),
        ).also(lanes::add)
    }

    /** What the map tells of the path [laneId], the same for two paths that differ in nothing. */
    fun told(laneId: String): List<Any> =
        lanes.filter { it.id == laneId }.flatMap { it.told() } +
            transitions.filter { it.passage.laneId == laneId }.map { listOf(it.visit, it.action, it.through, it.passage.callSeq, it.passage.uncertain) } +
            states.filter { it.passage.laneId == laneId }.map { seen -> listOf(seen.visit, seen.evidenceId, seen.signs.map { it.kind to it.text }) }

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
        private var at: At? = null
        private var pending: Move? = null
        private val said = mutableListOf<Said>()
        private val toasts = Toasts(packageName)

        /** The fields somebody typed into since the app came to this screen ([ScreenFacts.Field.slot]). */
        private val filled = LinkedHashSet<String>()
        private var through = ""

        /** The app's own languages, set by the session; empty when it follows the device. */
        private var appLocales = ""
        private var kept = 0
        private var missing = 0
        private var cut = false
        private val visits = mutableListOf<Pair<Place, MapVisit>>()
        val id: String get() = lane.id

        fun told(): List<MapVisit> = visits.map { it.second }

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
                    if (from != null) exits += Exit(from.place, outside, lane.id, visits.lastIndex)
                }
                return
            }
            val move = pending
            val language = appLocales.ifEmpty { screen.locales }
            val direct = from?.takeIf { move != null && through.isEmpty() }
            val opener = direct?.let { Opener(it.card.index, move!!.action.operation, move.control) }
            val previous = direct?.let { ScreenCards.Previous(it.card, it.look) }
            val now = At(cards.place(look, opener, language, screen, previous), look, checkNotNull(ScreenLook.facts(screen, packageName, toasts.new(screen))))
            val place = now.place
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
                transitions += Transition(from?.place, place, move?.action, through, passage, visits.size)
                if (move != null) states(from, now, screen, move, passage)
            }
            if (from?.card !== now.card) filled.clear()
            visits += place to visit(look, screen, call)
            cut = false
            at = now
            pending = null
            through = ""
            said.clear()
        }

        /** Adds a screen kept after the call [input] or, when that is null, after a wait: no step was made on it, but what it says may be gone by the next. */
        fun between(
            screen: StepScreen,
            input: Long?,
        ) {
            val from = at ?: return
            val move = pending ?: return
            if (through.isNotEmpty() || (input != null && input != move.callSeq)) return
            val look = ScreenLook.of(screen, packageName) ?: return
            val card = cards.find(look, null, "") ?: from.card.takeIf { ScreenCards.stays(from.look, look) } ?: return
            // Only a look that a step was made on has a place on the map; this one may never be one.
            val seen = look.hash.takeIf { it in card.looks } ?: if (card === from.card) from.look.hash else card.looks.keys.first()
            val now = At(card, look, checkNotNull(ScreenLook.facts(screen, packageName, toasts.new(screen))), Place(card.index, seen))
            val signs = now.facts.signsSince(from, now, scrolled = true).filter { it.kind in PASSING }
            if (signs.isNotEmpty()) said += Said(now, screen, signs)
        }

        /** What [now] shows since [from]; of another screen only what it says in passing. */
        private fun ScreenFacts.signsSince(
            from: At?,
            now: At,
            scrolled: Boolean,
        ): List<Sign> = if (from?.card === now.card) signsSince(from.facts, scrolled) else messagesSince(from?.facts)

        private fun states(
            from: At?,
            now: At,
            screen: StepScreen,
            move: Move,
            passage: MapPassage,
        ) {
            // What came back from another app is not what the action did.
            val signs = if (through.isEmpty()) now.facts.signsSince(from, now, move.action.operation in SCROLLS) else emptyList()
            val known = signs.mapTo(HashSet()) { it.kind to it.text }
            val holding = from?.facts?.fields.orEmpty().filter { it.filled && it.slot in filled && it.slot != move.typed }
            val names = holding.map { it.label }.filter { it.isNotEmpty() }
            if (through.isEmpty()) tries += from?.place to Try("", move.action, names, passage)
            val passed = said.map { said -> said to said.signs.filter { known.add(it.kind to it.text) } }.filter { it.second.isNotEmpty() }

            fun seen(
                at: At,
                screen: StepScreen,
                signs: List<Sign>,
            ) {
                places.putIfAbsent(screen.evidenceId, at.place)
                states += StateSeen(at.place, screen.evidenceId, screen.hasPicture, signs, from?.place, move.action, names, passage, visits.size)
            }
            val (here, elsewhere) = passed.partition { it.first.at.card === now.card }
            // The screen kept right after the action more likely has the toast in its picture.
            val told = signs.filter { it.kind == MapSignKind.MAP_SIGN_KIND_MESSAGE }.mapTo(HashSet()) { it.text }
            val telling = here.firstOrNull()?.first ?: said.firstOrNull { said -> said.at.card === now.card && said.signs.any { it.text in told } }
            val shown = here.flatMap { it.second } + signs
            if (shown.isNotEmpty()) seen(now, telling?.screen ?: screen, shown)
            elsewhere.groupBy { it.first.at.card }.values.forEach { said -> seen(said.first().first.at, said.first().first.screen, said.flatMap { it.second }) }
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
                    when (call.device.operation) {
                        "start_intent_activity" -> start(call)

                        // It may have done anything: what is shown next is not what the step before it led to.
                        "shell" -> leave()
                    }
                }

                // Outside the app the way out stays the action that left it, not the tap on "Allow".
                call.command.isMutation && through.isEmpty() -> {
                    pending = if (sent(call)) move(call, screen) else null
                    pending?.typed?.let(filled::add)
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
            said.clear()
            filled.clear()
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
            typed = if (call.command.hasSetText() || call.command.hasTypeText()) at?.facts?.field(screen?.target)?.slot else null,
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
        /** The title it had most often, rather not one of [passing], which it only showed after an action. */
        fun title(passing: Set<String>): String? {
            val titles =
                looks
                    .flatMap { look -> look.titles.entries.map { it.key to it.value } }
                    .groupBy({ it.first }, { it.second })
            return titles.minus(passing).ifEmpty { titles }.maxByOrNull { it.value.sum() }?.key
        }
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
        val names = names(all, states.groupBy({ screens.getValue(it.place) }, { seen -> seen.signs.map { ScreenLook.titled(it.text) } }))
        val states = states(screens)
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
                        .addAllStates(states.of(screen))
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
            .addAllIssues(issues.distinct())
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

    private fun states(screens: Map<Place, Screen>) = ScreenStates(states, screens::getValue, Screen::id, edits)

    /** The states of all screens after the edits. */
    fun states(): ScreenStates<*> = states(screens())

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
            if (crawl.attachedDeviceIdsCount == 0) return false
            val end = drawn.filter { devices[it.id] in crawl.attachedDeviceIdsList }.maxOfOrNull { it.startedAtMs } ?: 0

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
            drawn.filter { devices[it.id] in crawl.attachedDeviceIdsList }.flatMap { it.visitsList }.forEach { newest[it.screenId] = crawl }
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
    private fun names(
        screens: List<Screen>,
        passing: Map<Screen, List<List<String>>>,
    ): Map<Screen, String> {
        val used = screens.mapNotNull { it.name }.toHashSet()
        return screens.associateWith { screen ->
            screen.name ?: run {
                val name = screen.title(passing[screen].orEmpty().flatten().toSet()) ?: "Screen ${screens.indexOf(screen) + 1}"
                val free = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }.first { it !in used }
                free.also(used::add)
            }
        }
    }

    companion object {
        private const val BACK = 4

        /** What a screen says once and may not say any more at the next step. */
        val PASSING = setOf(MapSignKind.MAP_SIGN_KIND_MESSAGE, MapSignKind.MAP_SIGN_KIND_ERROR)

        /** Shows other parts of the same content. */
        private val SCROLLS = setOf("scroll", "swipe", "fling", "drag", "pinch")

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
            if (screen == null) return ActionLog.target(command)
            // A field without a name can only be found by what is in it.
            val typed = screen.nodes.filter { ScreenLook.editable(it) && !it.showingHint && it.text.isNotEmpty() }.mapTo(HashSet()) { it.text }
            val selector = ActionLog.target(screen.hide(command), typed)
            val node = targetNode(screen) ?: return selector
            // A field's own text is what someone typed.
            val field = ScreenLook.editable(node) || command.hasSetText() || command.hasTypeText() || command.hasClearText()
            val named = if (field) node.hint else ScreenLook.textOf(node)
            return (
                named?.ifBlank { null }?.takeIf { field || it !in typed }
                    ?: ScreenLook.textIn(screen, node)
                    ?: node.resourceName.ifEmpty { null }?.let { it.substringAfter(":id/") }
                    ?: ScreenLook.textBefore(screen, node).takeIf { field }
                    ?: selector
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

package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapArrow
import io.github.noamcohen48.tap.api.v1.MapExit
import io.github.noamcohen48.tap.api.v1.MapLane
import io.github.noamcohen48.tap.api.v1.MapLook
import io.github.noamcohen48.tap.api.v1.MapPassage
import io.github.noamcohen48.tap.api.v1.MapScreen
import io.github.noamcohen48.tap.api.v1.MapVisit
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.daemon.core.historyIssue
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
 */
internal class AppMapBuilder(
    private val packageName: String,
) {
    private val cards = ScreenCards()
    private val lanes = mutableListOf<Lane>()
    private val issues = mutableListOf<HistoryIssue>()
    private val arrows = LinkedHashMap<ArrowKey, MutableList<MapPassage>>()
    private val exits = HashMap<Int, LinkedHashMap<String, Int>>()

    private data class ArrowKey(
        val from: Int?,
        val to: Int,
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
                .setStartedAtMs(startedAtMs),
        ).also(lanes::add)

    fun issue(issue: HistoryIssue) {
        issues += issue
    }

    /** The path of one attached device. Add its steps in order. */
    inner class Lane(
        private val lane: MapLane.Builder,
    ) {
        private var at: Card? = null
        private var pending: Move? = null
        private var through = ""

        /** The app's own languages, set by the session; empty when it follows the device. */
        private var appLocales = ""
        private var kept = 0
        private var missing = 0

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
                    if (from != null) exits.getOrPut(from.index, ::LinkedHashMap).merge(outside, 1, Int::plus)
                }
                return
            }
            val move = pending
            val opener = if (from != null && move != null && through.isEmpty()) Opener(from.index, move.action.operation, move.control) else null
            val card = cards.place(look, opener, appLocales.ifEmpty { screen.locales }, screen)
            if (card !== from && (from != null || move != null)) {
                arrows.getOrPut(ArrowKey(from?.index, card.index, move?.action, through), ::mutableListOf) +=
                    MapPassage
                        .newBuilder()
                        .setLaneId(lane.id)
                        .setCallSeq(move?.callSeq ?: 0)
                        .setUncertain(move?.uncertain ?: false)
                        .build()
            }
            lane.addVisits(visit(card, look, screen, call))
            at = card
            pending = null
            through = ""
        }

        private fun visit(
            card: Card,
            look: ScreenLook,
            screen: StepScreen,
            call: LoggedEvent?,
        ): MapVisit =
            MapVisit
                .newBuilder()
                .setScreenId(id(card.index))
                .setLook(look.hash)
                .setEvidenceId(screen.evidenceId)
                .setDisplayWidth(screen.width)
                .setDisplayHeight(screen.height)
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

        fun build(): MapLane {
            if (missing > 0) {
                val message =
                    if (kept == 0) {
                        "device ${lane.serial}: its steps were run without keeping screens, so they are not on the map"
                    } else {
                        "device ${lane.serial}: the path is broken at steps without a screen ($missing)"
                    }
                issue(historyIssue(lane.connectionId, HistoryIssueKind.HISTORY_ISSUE_KIND_INCOMPLETE, message))
            }
            return lane.build()
        }
    }

    fun build(): AppMap {
        val drawn = lanes.map { it.build() }
        val over = cards.cards.associate { it.index to host(it) }
        val names = names()
        return AppMap
            .newBuilder()
            .setPackageName(packageName)
            .setLookRule(ScreenLook.RULE)
            .addAllScreens(
                cards.cards.map { card ->
                    MapScreen
                        .newBuilder()
                        .setId(id(card.index))
                        .setName(names.getValue(card.index))
                        .setSmallWindow(card.smallWindow)
                        .setOverScreenId(over[card.index]?.let(::id) ?: "")
                        .addAllLooks(
                            card.looks.values.sortedByDescending { it.visits }.map { look ->
                                MapLook
                                    .newBuilder()
                                    .setLook(look.hash)
                                    .setVisits(look.visits)
                                    .setEvidenceId(look.evidenceId)
                                    .build()
                            },
                        ).addAllExits(
                            exits[card.index].orEmpty().map { (name, times) ->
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
                        .setFromScreenId(key.from?.let(::id) ?: "")
                        .setToScreenId(id(key.to))
                        .setThroughPackage(key.through)
                        .addAllPassages(passages)
                        .apply { key.action?.let(::setAction) }
                        .build()
                },
            ).addAllLanes(drawn)
            .addAllIssues(issues)
            .build()
    }

    /** The whole screen a small window is opened from most often, through other small windows. */
    private fun host(card: Card): Int? {
        var current = card
        val seen = hashSetOf(card.index)
        while (current.smallWindow) {
            current =
                arrows.entries
                    .filter { (key, _) -> key.to == current.index && key.from != null && key.from !in seen }
                    .groupBy({ it.key.from!! }, { it.value.size })
                    .maxByOrNull { it.value.sum() }
                    ?.let { cards.cards[it.key] } ?: return null
            seen += current.index
        }
        return current.index.takeIf { it != card.index }
    }

    private fun names(): Map<Int, String> {
        val used = HashMap<String, Int>()
        return cards.cards.associate { card ->
            val name =
                card.titles.entries
                    .maxByOrNull { it.value }
                    ?.key ?: "Screen ${card.index + 1}"
            val count = used.merge(name, 1, Int::plus)!!
            card.index to if (count == 1) name else "$name ($count)"
        }
    }

    companion object {
        private const val BACK = 4

        private fun id(index: Int) = "s${index + 1}"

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
            val named = if (command.hasSetText() || command.hasTypeText() || command.hasClearText()) node.hint else ScreenLook.textOf(node)
            return (
                named?.ifBlank { null }
                    ?: inside.firstNotNullOfOrNull { ScreenLook.textOf(it) }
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

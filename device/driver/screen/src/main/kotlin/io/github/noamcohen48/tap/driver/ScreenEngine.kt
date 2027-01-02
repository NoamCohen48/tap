package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.api.v1.SelectorNarrowing
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.CommandHandler
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.InvalidCommandException
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.dispatch
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.selectors
import io.github.noamcohen48.tap.protocol.stamped
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Response
import java.util.IdentityHashMap

/**
 * The commands on what the screen shows, for one [Screen]. [run] compiles a request's selectors, hands it to
 * the caller's handler, usually a [ScreenHandlers], and builds the answer. Handlers return their result or
 * throw [CommandFailure]; a [StaleElementException] is [staleElement], by whether the mutation gate had
 * opened ([mappingStaleElements]). This is the only place responses are
 * built. Every response is stamped with its duration and the request identity it answers.
 */
class ScreenEngine(
    val screen: Screen,
    val objects: ElementAccess,
    private val compiler: SelectorCompiler,
    touch: ElementTouch,
    displays: TouchDisplays,
    scrolls: ScrollWatch,
    settling: Settling = NoSettling,
    hooks: TapHooks = TapHooks.NONE,
) {
    private val aim = InputAim()
    private val narrowing = SelectorNarrowingReader(compiler, objects)
    val visibleBounds = VisibleBounds(screen.context)
    val dump = ScreenDump(screen)
    internal val reachability = TouchReachability(screen)
    internal val gestures = GestureCommands(screen, objects, reachability, visibleBounds, OutsidePanel(screen), touch, hooks, scrolls, aim, displays)
    internal val fields = FieldCommands(objects, aim)
    internal val accessibilityActions = AccessibilityActionCommands(objects, aim)
    internal val waits = WaitCommands(screen, objects, settling)
    internal val queries = QueryCommands(objects, visibleBounds)

    /** Runs on the pipeline executor. Deadlines are measured from [CommandContext.acceptedAtMs]. */
    fun run(
        context: CommandContext,
        request: Request,
        generation: Long,
        explain: Boolean = true,
        handlers: (CommandTurn) -> CommandHandler,
    ): Response {
        var compiledOk = false
        aim.take()
        val taps = mutableListOf<ObservedTap>()
        val response =
            try {
                val compiled = compileSelectors(request).also { compiledOk = true }
                context.checkpoint()
                mappingStaleElements({ context.mutationStarted }) {
                    request.dispatch(handlers(CommandTurn(context, compiled, if (request.command.fast) Pace.FAST else Pace.NORMAL) { tap -> taps.add(tap) }))
                }
            } catch (failure: CommandFailure) {
                Responses.failure(
                    failure.code,
                    detail = failure.detail,
                    message = failure.remoteMessage,
                    matchCount = failure.matchCount,
                    lastState = failure.lastState,
                    conditionHolds = failure.conditionHolds,
                    narrowing = if (compiledOk && explain) explainMiss(context, request, failure) else null,
                )
            }
        val stamped = response.stamped(context.elapsed(), context.requestId, generation)
        val target = aim.take()
        if (!request.hasCommand() || !request.command.isMutation) return stamped
        val result = stamped.result.toBuilder().setMutationStarted(context.mutationStarted)
        target?.let(result::setInputTarget)
        val now = System.nanoTime()
        return stamped.toBuilder().setResult(result).addAllTapContacts(taps.map { tap ->
            tap.contact.toBuilder().setAgeNs(now - tap.timeNs).build()
        }).build()
    }

    /**
     * Why the command's selector resolved no node, for a `NOT_FOUND` or a `NO_MATCH` wait timeout
     * before any input was sent. Read once from the screen as it is now, within the narrowing's
     * time budget; never fails the response. Not for `snapshot`: a host loop polling a node into
     * existence gets `NOT_FOUND` on every poll and would pay the lookups each time.
     */
    private fun explainMiss(
        context: CommandContext,
        request: Request,
        failure: CommandFailure,
    ): SelectorNarrowing? {
        val missed =
            failure.code == ErrorCode.ERR_NOT_FOUND ||
                (failure.code == ErrorCode.ERR_WAIT_TIMEOUT && failure.detail == ErrorDetail.NO_MATCH)
        if (!missed || context.mutationStarted || request.bodyCase != Request.BodyCase.COMMAND) return null
        if (request.command.opCase == Command.OpCase.SNAPSHOT) return null
        return narrowing.explain(request.command.selectors, context::nowMs)
    }

    /**
     * Compiles every selector the command carries, once for the whole request. Package
     * ownership is already an ordinary predicate in the selector tree. The result is what every
     * poll of the command reuses. Session identity,
     * the timeout range and the shared structural validation already ran on the reader lane
     * (`RequestScreening`), so a request that reaches this point is well formed. A denied
     * selector never touches UI.
     */
    private fun compileSelectors(request: Request): CompiledSelectors {
        val compiled = CompiledSelectors(compiler)
        try {
            if (request.bodyCase == Request.BodyCase.COMMAND) request.command.selectors.forEach(compiled::add)
        } catch (invalid: InvalidCommandException) {
            throw invalid.toFailure()
        }
        return compiled
    }
}

/** One command being run: what its handler needs besides the engine. */
class CommandTurn internal constructor(
    val context: CommandContext,
    val selectors: CompiledSelectors,
    val pace: Pace,
    internal val observeTap: (ObservedTap) -> Unit,
)

/**
 * The request's compiled selectors, keyed by the (immutable) wire message instance the
 * command carries. A selector not seen by [add] is compiled on first use.
 */
class CompiledSelectors internal constructor(
    private val compiler: SelectorCompiler,
) {
    private val bySelector = IdentityHashMap<Selector, CompiledSelector>()

    internal fun add(selector: Selector) {
        bySelector[selector] = compiler.compile(selector)
    }

    operator fun get(selector: Selector): CompiledSelector =
        bySelector.getOrPut(selector) {
            try {
                compiler.compile(selector)
            } catch (invalid: InvalidCommandException) {
                throw invalid.toFailure()
            }
        }
}

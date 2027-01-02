package io.github.noamcohen48.tap.driver

/**
 * Waits until window animations are over and the controls stood in the same places for [STILL_MS],
 * the time `tap-agent` uses for the same question. Gives up after [LIMIT_MS], as long as the idle
 * wait it replaces would have held a screen that always moves; a transition that ran until then
 * still gets the time for one standstill.
 */
class Standstill(
    private val budget: WaitBudget,
    private val animationsOver: (maxMs: Long) -> Boolean,
    private val places: () -> Long?,
) {
    /** Whether the screen came to rest within the budget and the limits above. */
    fun await(): Boolean {
        val started = nowMs()
        val deadline = started + budget.remainingMs()
        if (!animationsOver(minOf(budget.remainingMs(), ANIMATION_LIMIT_MS))) return false
        val limit = minOf(deadline, maxOf(started + LIMIT_MS, nowMs() + AFTER_ANIMATION_MS))
        var last = places()
        var since = nowMs()
        while (true) {
            budget.checkCancelled()
            val now = nowMs()
            if (last != null && now - since >= STILL_MS) {
                // One that began meanwhile holds this up, and moves the controls after it.
                val animations = nowMs()
                if (!animationsOver(limit - animations)) return false
                if (nowMs() - animations < ANIMATED_MS) return true
                since = nowMs()
            }
            if (now >= limit) return false
            budget.sleep(LOOK_MS)
            val seen = places()
            if (seen == null || seen != last) since = nowMs()
            last = seen
        }
    }

    private fun nowMs() = budget.nowMs()

    companion object {
        const val STILL_MS = 150L
        const val LIMIT_MS = 1_000L
        const val ANIMATION_LIMIT_MS = 2_000L
        const val AFTER_ANIMATION_MS = 400L
        const val LOOK_MS = 40L

        /** The animation wait answers in a few milliseconds when nothing is animating. */
        const val ANIMATED_MS = 50L
    }
}

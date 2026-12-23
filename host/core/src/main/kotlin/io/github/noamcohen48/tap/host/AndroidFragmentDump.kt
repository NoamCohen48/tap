package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidActivityFragments
import io.github.noamcohen48.tap.api.v1.AndroidFragment
import io.github.noamcohen48.tap.api.v1.AndroidFragmentBackStackEntry
import io.github.noamcohen48.tap.api.v1.AndroidFragmentManager
import io.github.noamcohen48.tap.api.v1.AndroidFragmentOperation

/**
 * Reads AndroidX fragments from `dumpsys activity <package>/`. Android prints the activity headers;
 * the app's own copy of AndroidX prints the rest, so the layout follows the app's fragment version,
 * not the device. `.docs/system-controls.md` lists the versions read. App data (arguments, tags) is
 * printed in between and can hold line breaks: only a line at its exact indent counts.
 */
internal object AndroidFragmentDump {
    private val task = Regex("""TASK .* id=(\d+) userId=(\d+)(?: .*)?""")
    private val activity = Regex(""" {2}ACTIVITY (\S+) [0-9a-f]+ pid=(\d+|\(not running\))(?: .*)?""")
    private val fragmentActivity = Regex(""" {4}Local FragmentActivity [0-9a-f]+ State:""")

    // AndroidX ends this line without a line break: the first manager line follows on it.
    private val activityState = Regex(""" {6}mCreated=\w+ mResumed=(true|false) mStopped=(?:true|false)(.*)""")

    private const val NO_ACTIVITY = "Bad activity command, or no activities match:"
    private val failures = listOf("    Failure while dumping the activity:", "    Got a RemoteException while dumping the activity")

    /** FragmentManager's RESUMED before AndroidX fragment 1.3 (4) and since (7). */
    private val resumedStates = setOf(4, 7)

    private class Task(val id: Int, val userId: Int) {
        val activities = mutableListOf<AndroidActivityFragments>()
    }

    /** Activities of [pkg] only, the top one first. */
    fun activities(dump: String, pkg: String, apiLevel: Int): List<AndroidActivityFragments> {
        val lines = dump.lines()
        val headers = lines.indices.filter { task.matches(lines[it]) || activity.matches(lines[it]) }
        if (headers.isEmpty()) {
            if (lines.any { it.startsWith(NO_ACTIVITY) || it.trim() == "(nothing)" }) return emptyList()
            unknown()
        }
        val tasks = mutableListOf<Task>()
        headers.forEachIndexed { i, at ->
            val taskHeader = task.matchEntire(lines[at])
            if (taskHeader != null) {
                tasks += Task(taskHeader.groupValues[1].toInt(), taskHeader.groupValues[2].toInt())
                return@forEachIndexed
            }
            val (flattened, pid) = activity.matchEntire(lines[at])!!.destructured
            val component = androidComponent(flattened) ?: unknown()
            if (component.packageName != pkg) return@forEachIndexed
            val owner = tasks.lastOrNull() ?: unknown()
            val body = lines.subList(at + 1, headers.getOrElse(i + 1) { lines.size })
            if (body.any { line -> failures.any(line::startsWith) }) {
                throw AndroidSystemException("$pkg did not answer the fragment dump: its main thread is busy or its process is frozen")
            }
            val result = AndroidActivityFragments.newBuilder()
                .setComponent(component).setTaskId(owner.id).setUserId(owner.userId)
                .setLoaded(pid.first().isDigit() && body.any(String::isNotBlank))
            if (result.loaded) manager(body)?.let(result::setFragmentManager)
            owner.activities += result.build()
        }
        // Android walks its list backwards: tasks come out bottom first, and so do the activities in
        // them, except on API 29, whose list had each task's activities bottom first already.
        return tasks.asReversed().flatMap { if (apiLevel >= 30) it.activities.asReversed() else it.activities }
    }

    private fun manager(body: List<String>): AndroidFragmentManager? {
        val at = body.indexOfFirst(fragmentActivity::matches)
        if (at < 0) return null
        val (resumed, rest) = body.getOrNull(at + 1)?.let(activityState::matchEntire)?.destructured ?: unknown()
        val manager = Reader(listOf(rest) + body.drop(at + 2)).manager("    ")
        return manager.build(manager.state.takeIf { resumed.toBoolean() && it in resumedStates })
    }

    private class Manager(val fragments: List<Fragment>, val added: List<String>, val backStack: List<Entry>, val state: Int) {
        /** [resumedState] is the state a resumed fragment has, or null when the activity is not resumed. */
        fun build(resumedState: Int?): AndroidFragmentManager {
            val byLabel = fragments.associateBy { it.label }
            // The newest transaction that touched a fragment the manager no longer has added is the
            // one that took it off the screen.
            fun left(fragment: Fragment) = backStack.indexOfLast { entry -> entry.operations.any { it.second == fragment.label } }
            val ordered = fragments.sortedWith(
                compareByDescending<Fragment> { it.added }
                    .thenByDescending { if (it.added) added.indexOf(it.label) else left(it) },
            )
            return AndroidFragmentManager.newBuilder()
                .addAllFragments(ordered.map { it.build(resumedState) })
                .addAllBackStack(
                    backStack.asReversed().map { entry ->
                        val result = AndroidFragmentBackStackEntry.newBuilder()
                        entry.name?.let(result::setName)
                        result.addAllOperations(
                            entry.operations.map { (action, label) ->
                                AndroidFragmentOperation.newBuilder().setAction(action)
                                    .setFragmentId(byLabel[label]?.id ?: labelId.find(label)?.groupValues?.get(1).orEmpty())
                                    .setClassName(className(label)).build()
                            },
                        ).build()
                    },
                ).build()
        }
    }

    private class Entry {
        var name: String? = null
        val operations = mutableListOf<Pair<String, String>>()
    }

    private class Fragment(
        val label: String,
        val id: String,
        val tag: String?,
        val state: Int,
        val added: Boolean,
        val hidden: Boolean,
        val detached: Boolean,
        val hasView: Boolean,
        val children: Manager?,
    ) {
        fun build(resumedState: Int?): AndroidFragment {
            val result = AndroidFragment.newBuilder()
                .setId(id).setClassName(className(label)).setAdded(added).setHidden(hidden)
                .setDetached(detached).setHasView(hasView).setResumed(state == resumedState)
            tag?.let(result::setTag)
            children?.takeIf { it.fragments.isNotEmpty() || it.backStack.isNotEmpty() }
                ?.let { result.setChildren(it.build(resumedState)) }
            return result.build()
        }
    }

    private val label = Regex("""([^\s{}]*)\{[0-9a-f]+[ }].*""")
    private val labelId = Regex("""^[^\s{}]*\{[0-9a-f]+} \(([^ )]+)""")

    private fun className(text: String): String = label.matchEntire(text)?.groupValues?.get(1).orEmpty()

    private enum class Section { ADDED, BACK_STACK, OTHER }

    private val sections = mapOf(
        "Added Fragments:" to Section.ADDED,
        "Back Stack:" to Section.BACK_STACK,
        "Fragments Created Menus:" to Section.OTHER,
        "Back Stack Indices:" to Section.OTHER,
        "Pending Actions:" to Section.OTHER,
    )
    private const val ACTIVE = "Active Fragments:"
    private const val END = "FragmentManager misc state:"
    private const val FRAGMENT_START = "    mFragmentId=#"
    private val item = Regex(""" {2}#\d+: (.*)""")
    private val itemNumber = Regex("""^#\d+: """)
    private val entryName = Regex(""" {4}mName=(.*) mIndex=-?\d+ mCommitted=(?:true|false)""")
    private val operation = Regex(""" {6}Op #\d+: (\S+) (.*)""")
    private val managerState = Regex(""" {2}mCurState=(-?\d+) .*""")
    private val state = Regex("""mState=(-?\d+) .*\bmWho=(\S+) mBackStackNesting=.*""")
    private val added = Regex("""mAdded=(true|false) .*""")
    private val visibility = Regex("""mHidden=(true|false) mDetached=(true|false) .*""")

    private class Reader(private val lines: List<String>) {
        private var at = 0

        private fun startsFragment(index: Int, prefix: String): Boolean =
            lines[index].startsWith(prefix) && lines.getOrNull(index + 1)?.startsWith(prefix + FRAGMENT_START) == true

        /** Reads one manager printed at [prefix], up to its closing state. A dump that ends before it was cut off. */
        fun manager(prefix: String): Manager {
            val fragments = mutableListOf<Fragment>()
            val addedLabels = mutableListOf<String>()
            val backStack = mutableListOf<Entry>()
            var section = Section.OTHER
            while (at < lines.size) {
                val starts = startsFragment(at, prefix)
                val line = lines[at++]
                if (!line.startsWith(prefix)) continue
                val text = line.removePrefix(prefix)
                if (starts) {
                    // Fragment 1.2 and 1.3.0 print the first fragment on the heading's line, 1.0 and
                    // 1.1 number them.
                    fragments += fragment(text.removePrefix(ACTIVE).trimStart().replaceFirst(itemNumber, ""), prefix)
                    continue
                }
                if (text == END) return Manager(fragments, addedLabels, backStack, closingState(prefix))
                val heading = sections[text]
                if (heading != null) {
                    section = heading
                    continue
                }
                val listed = item.matchEntire(text)?.groupValues?.get(1)
                when (section) {
                    Section.ADDED -> listed?.let(addedLabels::add)
                    Section.BACK_STACK -> {
                        if (listed != null) backStack += Entry()
                        val entry = backStack.lastOrNull() ?: continue
                        entryName.matchEntire(text)?.let { entry.name = it.groupValues[1].takeIf { name -> name != "null" } }
                        operation.matchEntire(text)?.let {
                            entry.operations += it.groupValues[1].removePrefix("OP_") to it.groupValues[2]
                        }
                    }
                    Section.OTHER -> Unit
                }
            }
            unknown()
        }

        private fun closingState(prefix: String): Int {
            while (at < lines.size) {
                val line = lines[at++]
                if (!line.startsWith(prefix)) continue
                managerState.matchEntire(line.removePrefix(prefix))?.let { return it.groupValues[1].toInt() }
            }
            unknown()
        }

        private fun fragment(label: String, managerPrefix: String): Fragment {
            val prefix = "$managerPrefix    "
            val tag = lines[at++].substringAfter(" mTag=", "null").takeIf { it != "null" }
            var status: MatchResult? = null
            var isAdded: MatchResult? = null
            var shown: MatchResult? = null
            var hasView = false
            var children: Manager? = null
            while (at < lines.size) {
                val line = lines[at]
                // Fragment 1.0 leaves the child manager out when the fragment never used it.
                if (startsFragment(at, managerPrefix) || line == managerPrefix + END ||
                    (line.startsWith(managerPrefix) && line.removePrefix(managerPrefix) in sections)
                ) break
                at++
                if (!line.startsWith(prefix)) continue
                val text = line.removePrefix(prefix)
                if (text.startsWith("Child ")) {
                    children = manager("$prefix  ")
                    break
                }
                // Fixed fields come first; what follows can repeat their text from app data.
                status = status ?: state.matchEntire(text)
                isAdded = isAdded ?: added.matchEntire(text)
                shown = shown ?: visibility.matchEntire(text)
                if (text.startsWith("mView=")) hasView = true
            }
            if (status == null || isAdded == null || shown == null) unknown()
            return Fragment(
                label = label,
                id = status.groupValues[2],
                tag = tag,
                state = status.groupValues[1].toInt(),
                added = isAdded.groupValues[1].toBoolean(),
                hidden = shown.groupValues[1].toBoolean(),
                detached = shown.groupValues[2].toBoolean(),
                hasView = hasView,
                children = children,
            )
        }
    }

    private fun unknown(): Nothing = throw AndroidSystemException("Unrecognized Android fragment dump format")
}

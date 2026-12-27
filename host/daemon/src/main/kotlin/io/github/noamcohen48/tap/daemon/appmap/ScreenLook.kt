package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.FrontWindow
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.api.v1.ToastEvent
import io.github.noamcohen48.tap.api.v1.WindowKind
import java.security.MessageDigest

/** One kept screen of a step: its structure, and where the step aimed on it. */
internal class StepScreen(
    val evidenceId: String,
    val nodes: List<ScreenNode>,
    val displayWidth: Int,
    val displayHeight: Int,
    val hasPicture: Boolean = false,
    val target: Bounds? = null,
    val touchX: Int? = null,
    val touchY: Int? = null,
    /** The device's languages then, as BCP 47 tags; empty when they were not read. */
    val locales: String = "",
    val nightMode: Boolean = false,
    val fontScale: Float = 0f,
    /** The app in front, for a screen that was not kept because it is not the app under test. */
    val otherPackage: String? = null,
    /** Since the screen before the previous input. */
    val toasts: List<ToastEvent> = emptyList(),
    /** An action that was made here, without what was typed ([TypedValues]). */
    val hide: (Command) -> Command = { it },
) {

    // A dump without the display size: no window reaches past the display, so the largest edges are close.
    val width: Int = displayWidth.takeIf { it > 0 } ?: nodes.maxOfOrNull { it.bounds.right } ?: 0
    val height: Int = displayHeight.takeIf { it > 0 } ?: nodes.maxOfOrNull { it.bounds.bottom } ?: 0

    /** How much of the display [bounds] covers, 0 to 1. */
    fun share(bounds: Bounds): Double {
        val display = width.toLong() * height
        if (display <= 0) return 1.0
        return area(bounds).toDouble() / display
    }

    /** The size of a [window], given by its nodes. A page that slides in is as big as the display before all of it shows. */
    fun share(window: List<ScreenNode>): Double = window.first().let { share(if (it.hasFullBounds()) it.fullBounds else it.bounds) }

    companion object {
        fun otherApp(
            evidenceId: String,
            packageName: String,
        ) = StepScreen(evidenceId, emptyList(), 0, 0, otherPackage = packageName)
    }
}

private fun area(bounds: Bounds): Long =
    (bounds.right - bounds.left).coerceAtLeast(0).toLong() * (bounds.bottom - bounds.top).coerceAtLeast(0)

/** Something on a screen that takes an input, by its resource name and what it says. */
internal data class ScreenControl(
    val resourceName: String,
    val text: String,
) {
    /** What it is known by on another visit. */
    val key: String get() = resourceName.ifEmpty { text }
}

/**
 * What identifies a screen of one app.
 *
 * [hash] depends only on structure: per node of the app's own windows, the window, the resource name
 * and class or, for a node without a resource name, its depth and the input it accepts. Texts, list
 * rows, the keyboard, system bars, snackbars, text handles and, next to another window, those under
 * [MIN_WINDOW_SHARE] of the display (tooltips, toasts) are left out, so language, font size, theme and data do not change it.
 *
 * [elements], [words], [frame] and [title] describe the front window and are used to join looks and name
 * screens. [frame] is the part of [words] that belongs to the screen rather than to its data: without
 * list rows and with every number as `#`. It tells apart the screens of an app that names no elements.
 */
internal class ScreenLook(
    val hash: String,
    val smallWindow: Boolean,
    val elements: Set<String>,
    val words: Set<String>,
    val frame: Set<String>,
    val title: String?,
) {
    companion object {
        /** Raise with any change to what goes into [hash]: looks of different rules never compare. */
        const val RULE = 1

        const val MIN_WINDOW_SHARE = 0.04

        /** A front window covering less of the display is a dialog, a menu or a sheet. */
        const val FULL_WINDOW_SHARE = 0.9

        /** Something that takes a long press and covers less of its window is an item, not the screen. */
        private const val ITEM_SHARE = 0.5

        /** One text is a button or a line; an item says more. */
        private const val ITEM_TEXTS = 2

        private const val TITLE_CHARS = 50
        private const val LABEL_CHARS = 80
        private const val MAX_MESSAGE = 1000
        private const val CONTENT = "android:id/content"
        private const val SYSTEM_UI = "com.android.systemui"
        private val SPACES = Regex("\\s+")
        private val NUMBER = Regex("\\p{Nd}+")
        private val LISTS = listOf("RecyclerView", "ListView", "GridView")
        private val SNACKBAR = listOf(":id/snackbar_text", ":id/snackbar_action")

        /** Material's icons in a field, which come and go with its error. */
        private val FIELD_PARTS = listOf(":id/text_input_error_icon", ":id/text_input_end_icon")
        private val DECOR =
            setOf(
                "android:id/insertion_handle",
                "android:id/selection_start_handle",
                "android:id/selection_end_handle",
                "android:id/navigationBarBackground",
                "android:id/statusBarBackground",
            )

        /** The look of [packageName] on [screen], or null when none of its windows shows. */
        fun of(
            screen: StepScreen,
            packageName: String,
        ): ScreenLook? {
            val windows = windowsOf(screen, packageName)
            if (windows.isEmpty()) return null
            val parts = sortedSetOf<String>()
            windows.forEachIndexed { index, nodes ->
                parts += "$index|window"
                WindowTree(nodes).structure().forEach { node ->
                    parts +=
                        if (node.resourceName.isEmpty()) {
                            "$index|${node.depth}|${accepts(node)}"
                        } else {
                            "$index|${shortName(node.resourceName)}|${node.className}"
                        }
                }
            }
            val front = WindowTree(windows.last())
            return ScreenLook(
                hash = "look/$RULE:" + sha256(parts.joinToString("\n")).take(16),
                smallWindow = screen.share(windows.last()) < FULL_WINDOW_SHARE,
                elements = front.structure().mapNotNullTo(LinkedHashSet()) { node -> node.resourceName.ifEmpty { null }?.let(::shortName) },
                words = front.words(),
                frame = front.frame(),
                title = front.title(),
            )
        }

        /** The app is in front and has drawn nothing yet: `android:id/content` is empty, and no title shows. */
        fun isBlank(
            screen: StepScreen,
            packageName: String,
        ): Boolean {
            val nodes = windowsOf(screen, packageName).flatten()
            return nodes.any { it.resourceName == CONTENT } &&
                nodes.zipWithNext().none { (node, next) ->
                    node.resourceName == CONTENT && next.windowIndex == node.windowIndex && next.depth > node.depth
                } && nodes.all { textOf(it).isNullOrBlank() }
        }

        /** What takes an input in the front window of [packageName], without the items of lists. */
        fun controls(
            screen: StepScreen,
            packageName: String,
        ): Set<ScreenControl> = windowsOf(screen, packageName).lastOrNull()?.let { WindowTree(it).controls() }.orEmpty()

        /**
         * What tells the states of [packageName]'s screen apart, which [of] leaves out; null when none of its windows
         * shows. [toasts] are the new ones among those of the screen.
         */
        fun facts(
            screen: StepScreen,
            packageName: String,
            toasts: Set<String>,
        ): ScreenFacts? {
            val windows = windowsOf(screen, packageName)
            if (windows.isEmpty()) return null
            val trees = windows.map(::WindowTree)
            val areas = HashMap<String, List<Int>>()
            val facts = trees.flatMapIndexed { index, tree -> tree.facts("$index", areas) }
            return ScreenFacts(
                facts = facts,
                messages = trees.flatMapTo(LinkedHashSet()) { it.messages() },
                toasts = toasts,
                areas = areas,
                fields = trees.flatMapIndexed { index, tree -> tree.fields("$index") },
                keyboard = screen.nodes.any { it.windowKind == WindowKind.WINDOW_KIND_INPUT_METHOD },
                conditions = listOf(screen.width, screen.height, screen.locales, screen.fontScale),
            )
        }

        /**
         * Largest first: a popup is always smaller than the screen it is over, while the order of
         * windows in a dump depends on which one has focus.
         */
        private fun windowsOf(
            screen: StepScreen,
            packageName: String,
        ): List<List<ScreenNode>> =
            appWindows(screen)
                .filter { it.first().windowPackage == packageName }
                .sortedByDescending { screen.share(it) }

        /** The package of the largest application or system window that is not a bar, or null. */
        fun frontPackage(screen: StepScreen): String? =
            screen.otherPackage ?: appWindows(screen)
                .ifEmpty {
                    windows(screen).filter {
                        it.first().windowKind == WindowKind.WINDOW_KIND_SYSTEM && screen.share(it) >= MIN_WINDOW_SHARE
                    }
                }
                .maxByOrNull { screen.share(it) }
                ?.first()
                ?.windowPackage
                ?.ifEmpty { null }

        /**
         * The window that is over the others, of any package; null when none shows. System UI's own
         * windows count only over the whole display (the shade, the lock screen): its heads-up
         * notifications and volume panel come and go by themselves.
         */
        fun front(screen: StepScreen): FrontWindow? {
            val system =
                windows(screen).filter {
                    val root = it.first()
                    val least = if (root.windowPackage == SYSTEM_UI) FULL_WINDOW_SHARE else MIN_WINDOW_SHARE
                    root.windowKind == WindowKind.WINDOW_KIND_SYSTEM && screen.share(it) >= least
                }
            // Of two windows of one size the last counts, and the system's is over the app's.
            val window = (appWindows(screen) + system).sortedByDescending { screen.share(it) }.lastOrNull() ?: return null
            val popup = screen.share(window) < FULL_WINDOW_SHARE
            val tree = WindowTree(window)
            return FrontWindow
                .newBuilder()
                .setPackageName(window.first().windowPackage)
                .setPopup(popup)
                // A menu is named by its entries; what a page without a heading shows first is only its content.
                .setTitle((if (popup) tree.title() else tree.heading()).orEmpty())
                .setText(if (popup) tree.message().take(MAX_MESSAGE) else "")
                .setMoving(window.first().hasFullBounds())
                .build()
        }

        private fun windows(screen: StepScreen): List<List<ScreenNode>> = screen.nodes.groupBy { it.windowIndex }.values.toList()

        /**
         * The windows of apps, without tooltips and toasts. A dump can hold an open menu and not the
         * screen under it (Compose), so a small window that is the only one counts.
         */
        private fun appWindows(screen: StepScreen): List<List<ScreenNode>> {
            // UNSPECIFIED: a driver that does not report window kinds.
            val windows =
                windows(screen).filter {
                    it.first().windowKind == WindowKind.WINDOW_KIND_APPLICATION || it.first().windowKind == WindowKind.WINDOW_KIND_UNSPECIFIED
                }
            return windows.filter { screen.share(it) >= MIN_WINDOW_SHARE }.ifEmpty { windows.takeIf { it.size == 1 }.orEmpty() }
        }

        /** `android:id/button1` stays whole; the app's own names lose their package, which a build variant changes. */
        fun shortName(resource: String): String =
            if (resource.startsWith("android:")) resource else resource.substringAfter(":id/", resource)

        private fun accepts(node: ScreenNode): String =
            buildString {
                if (NodeFlag.FLAG_CLICKABLE in node.flagsList) append('c')
                if (NodeFlag.FLAG_LONG_CLICKABLE in node.flagsList) append('l')
                if (NodeFlag.FLAG_CHECKABLE in node.flagsList) append('k')
                if (NodeFlag.FLAG_SCROLLABLE in node.flagsList) append('s')
                if (NodeFlag.FLAG_EDITABLE in node.flagsList) append('e')
            }

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun line(text: String) = text.trim().replace(SPACES, " ")

        /** [text] in one line, with every number as the same one: a counter is not another text. */
        fun plain(text: String) = line(text).replace(NUMBER, "#")

        /** [text] as the title of a screen. */
        fun titled(text: String) = line(text).let { if (it.length <= TITLE_CHARS) it else it.take(TITLE_CHARS - 1).trimEnd() + "…" }

        /** The first text inside [node] that nobody typed. */
        fun textIn(
            screen: StepScreen,
            node: ScreenNode,
        ): String? = windowOf(screen, node).textIn(node)

        /** The text just before [node], which often names it. */
        fun textBefore(
            screen: StepScreen,
            node: ScreenNode,
        ): String? = windowOf(screen, node).textBefore(node)

        private fun windowOf(
            screen: StepScreen,
            node: ScreenNode,
        ) = WindowTree(screen.nodes.filter { it.windowIndex == node.windowIndex })

        /** What such a node shows is what someone typed. */
        fun editable(node: ScreenNode): Boolean = NodeFlag.FLAG_EDITABLE in node.flagsList || node.className.endsWith("EditText")

        fun textOf(node: ScreenNode): String? =
            (if (node.showingHint) "" else node.text).trim().ifEmpty { node.contentDescription.trim() }.ifEmpty { null }
    }

    /** One window's nodes, in pre-order, with the parts that are not the screen's own marked. */
    private class WindowTree(
        private val nodes: List<ScreenNode>,
    ) {
        private val parents = IntArray(nodes.size) { -1 }
        private val passing = BooleanArray(nodes.size)
        private val rows = BooleanArray(nodes.size)

        init {
            val open = ArrayDeque<Int>()
            nodes.forEachIndexed { index, node ->
                while (open.isNotEmpty() && nodes[open.last()].depth >= node.depth) open.removeLast()
                parents[index] = open.lastOrNull() ?: -1
                open.addLast(index)
            }
            nodes.indices.filter { decor(nodes[it]) }.forEach(::dropWithWrappers)
            nodes.indices.forEach { index ->
                val parent = parents[index]
                rows[index] = parent >= 0 && (rows[parent] || (isList(parent) && !isPager(parents[parent])))
            }
        }

        private fun isList(index: Int) = LISTS.any { nodes[index].className.endsWith(it) }

        /** A ViewPager2 holds a RecyclerView, whose children are whole pages. */
        private fun isPager(index: Int) = index >= 0 && nodes[index].className.endsWith("ViewPager")

        /** The nodes that say which screen this is; the root says nothing. */
        fun structure(): List<ScreenNode> = nodes.filterIndexed { index, _ -> parents[index] >= 0 && !passing[index] && !rows[index] }

        /** The field each node is in, or is; -1 when none. */
        private val fields = IntArray(nodes.size)

        init {
            nodes.forEachIndexed { index, node -> fields[index] = if (editable(node)) index else parents[index].let { if (it < 0) -1 else fields[it] } }
        }

        /** A field, or the part of it that repeats what it holds: Compose gives that a text of its own. */
        private fun typed(index: Int): Boolean {
            val field = fields[index]
            if (field < 0 || field == index) return field == index
            val said = signs(textOf(nodes[index]) ?: return false)
            // Dots stand for a password.
            return said.isEmpty() || said == signs(nodes[field].text)
        }

        /** Without what a field adds to a value: "(555) 01" for "55501". */
        private fun signs(text: String) = text.filter(Char::isLetterOrDigit)

        /**
         * A button of a toolbar: it takes a long press to show its name. An item says something itself, or in
         * the elements in it.
         */
        private fun named(index: Int): Boolean {
            val node = nodes[index]
            return node.className.endsWith("Button") && node.text.isEmpty() && node.contentDescription.isNotEmpty() && end(index) == index + 1 && !items[parents[index]]
        }

        /** Every text shown, rows included: a dialog's choices are often a list. Never what a field holds. */
        fun words(): Set<String> =
            nodes.filterIndexed { index, _ -> !passing[index] && !typed(index) }.mapNotNullTo(LinkedHashSet(), ::textOf)

        /**
         * The nodes that are list items or in one. Compose and Flutter report no list class, so there an
         * item is known by its form: it takes a long press, or it stands next to another one built the
         * same way that also says at least two things. That covers the closed tabs of a tab bar as well,
         * and not the open one, which takes no tap.
         */
        private val items: BooleanArray by lazy {
            val shapes = IntArray(nodes.size)
            val children = List(nodes.size) { mutableListOf<Int>() }
            for (index in nodes.indices.reversed()) {
                val node = nodes[index]
                val inside = children[index].asReversed().map { shapes[it] }
                shapes[index] = listOf(node.className, accepts(node), node.resourceName, inside).hashCode()
                if (parents[index] >= 0) children[parents[index]] += index
            }
            val items = rows.copyOf()
            for (index in nodes.indices) {
                val repeated =
                    children[index]
                        .filter { says(it) >= ITEM_TEXTS }
                        .groupBy { shapes[it] }
                        .values
                        .filter { it.size > 1 }
                repeated.flatten().forEach { items[it] = true }
                // A text field takes a long press too, to select in it.
                val held = NodeFlag.FLAG_LONG_CLICKABLE in nodes[index].flagsList && !editable(nodes[index])
                if (index > 0 && held && part(index) < ITEM_SHARE) items[index] = true
                if (parents[index] >= 0 && items[parents[index]]) items[index] = true
            }
            items
        }

        /** The texts of the screen itself. */
        fun frame(): Set<String> =
            nodes
                .filterIndexed { index, _ -> !passing[index] && !items[index] && !typed(index) }
                .mapNotNullTo(LinkedHashSet()) { textOf(it)?.let(::plain) }

        fun controls(): Set<ScreenControl> =
            nodes.indices
                .filter { parents[it] >= 0 && !passing[it] && !items[it] && accepts(nodes[it]).any { flag -> flag != 's' } }
                .mapNotNullTo(LinkedHashSet()) { index ->
                    val node = nodes[index]
                    val text =
                        if (editable(node)) {
                            node.hint.ifBlank { null }
                        } else {
                            (index until end(index)).firstNotNullOfOrNull { inside -> nodes[inside].takeIf { !typed(inside) }?.let(::textOf) }
                        }
                    ScreenControl(shortName(node.resourceName), text?.let(::plain).orEmpty()).takeIf { it.key.isNotEmpty() }
                }

        /** Where each node is in the tree, below the window. */
        private val places: List<String> by lazy {
            val children = IntArray(nodes.size)
            val places = ArrayList<String>(nodes.size)
            for (parent in parents) places += if (parent < 0) "" else "${places[parent]}/${children[parent]++}"
            places
        }

        /** The elements of the screen itself. Adds the bounds of what scrolls, and of the window, to [areas]. */
        fun facts(
            window: String,
            areas: MutableMap<String, List<Int>>,
        ): List<Fact> {
            val area = arrayOfNulls<String>(nodes.size)
            return nodes.indices.mapNotNull { index ->
                val node = nodes[index]
                val parent = parents[index]
                val path = window + places[index]
                val scrolls = parent < 0 || NodeFlag.FLAG_SCROLLABLE in node.flagsList
                if (scrolls) areas[path] = node.bounds.run { listOf(left, top, right, bottom) }
                // What scrolls is itself in the area around it.
                area[index] = if (scrolls) path else area[parent]
                if (parent < 0 || passing[index] || (items[index] && !named(index)) || FIELD_PARTS.any(node.resourceName::endsWith)) return@mapNotNull null
                val text = if (typed(index)) "" else textOf(node)?.let(::line).orEmpty()
                val control = accepts(node).any { it != 's' }
                if (text.isEmpty() && !control && node.error.isEmpty()) return@mapNotNull null
                Fact(
                    name = shortName(node.resourceName),
                    label = label(index).take(LABEL_CHARS),
                    text = text,
                    plain = plain(text),
                    written = node.text.isNotEmpty(),
                    error = line(node.error),
                    control = control,
                    enabled = NodeFlag.FLAG_ENABLED in node.flagsList,
                    checked = if (NodeFlag.FLAG_CHECKABLE in node.flagsList) NodeFlag.FLAG_CHECKED in node.flagsList else null,
                    selected = NodeFlag.FLAG_SELECTED in node.flagsList,
                    path = path,
                    area = area[parent]!!,
                    field = fields[index].let { if (it < 0) "" else window + places[it] },
                    bounds = node.bounds,
                )
            }
        }

        /** What a person would call the element: a field's hint, its text or one in it, its name, else the text just before it. */
        private fun label(index: Int): String {
            val node = nodes[index]
            val own = node.hint.ifBlank { null }?.takeIf { editable(node) }
            val text = own ?: (index until end(index)).firstNotNullOfOrNull { at -> nodes[at].takeIf { !typed(at) }?.let(::textOf) }
            return line(text ?: textBefore(index).takeIf { !editable(node) || node.resourceName.isEmpty() } ?: shortName(node.resourceName))
        }

        fun textIn(node: ScreenNode): String? = at(node).let { index -> (index + 1 until end(index)).firstNotNullOfOrNull { inside -> nodes[inside].takeIf { !typed(inside) }?.let(::textOf) } }

        fun textBefore(node: ScreenNode): String? = textBefore(at(node))

        private fun at(node: ScreenNode) = nodes.indexOfFirst { it === node }

        private fun textBefore(index: Int): String? =
            (index - 1 downTo 0).firstOrNull { parents[it] == parents[index] && !typed(it) && textOf(nodes[it]) != null }?.let { textOf(nodes[it]) }

        /** The snackbars. */
        fun messages(): List<String> = nodes.filter { it.resourceName.endsWith(SNACKBAR.first()) }.mapNotNull { textOf(it)?.let(::line) }

        fun fields(window: String): List<ScreenFacts.Field> =
            nodes.indices.filter { !passing[it] && !items[it] && editable(nodes[it]) }.map { index ->
                val node = nodes[index]
                ScreenFacts.Field(
                    path = window + places[index],
                    slot = shortName(node.resourceName).ifEmpty { "$window/$index" },
                    label = label(index).take(LABEL_CHARS),
                    value = if (node.showingHint) "" else line(node.text),
                    secret = if (node.password) (index + 1 until end(index)).filter { typed(it) || (nodes[it].text.isEmpty() && nodes[it].className.endsWith("TextView")) }.mapTo(HashSet()) { window + places[it] } else emptySet(),
                    focused = NodeFlag.FLAG_FOCUSED in node.flagsList,
                    bounds = node.bounds,
                )
            }

        /** How many nodes in and under this one show a text. */
        private fun says(index: Int): Int = (index until end(index)).count { textOf(nodes[it]) != null }

        /** How much of the window the node covers. */
        private fun part(index: Int): Double = area(nodes[index].bounds).toDouble() / area(nodes[0].bounds).coerceAtLeast(1)

        /** The first text that is neither a control, a field, its error nor a list row; for a menu, its first entries. */
        fun title(): String? {
            val errors = errors()
            return titled(plainTexts(errors).firstOrNull()?.let { nodes[it].text } ?: entries(errors).take(2).joinToString(", ")).ifEmpty { null }
        }

        /** The title when a text of its own says it; the chosen tab is one of several names of the page. */
        fun heading(): String? = plainTexts(errors()).firstOrNull { !chosen(it) }?.let { titled(nodes[it].text) }

        /** The texts after the one that is the title, one per line; that one too when the title is only its start. */
        fun message(): String {
            val texts = plainTexts(errors()).map { nodes[it].text.trim() }.toList()
            return texts.drop(if (texts.isNotEmpty() && texts[0].length > TITLE_CHARS) 0 else 1).joinToString("\n")
        }

        private fun errors(): Set<String> = nodes.mapNotNullTo(HashSet()) { it.error.trim().ifEmpty { null } }

        /** The texts that are neither a control, a field, its error nor a list row. */
        private fun plainTexts(errors: Set<String>): Sequence<Int> =
            nodes.indices.asSequence().filter { index ->
                val node = nodes[index]
                node.text.isNotBlank() && !node.showingHint && !passing[index] && !rows[index] && !typed(index) && !control(index) && node.text.trim() !in errors
            }

        private fun entries(errors: Set<String>): List<String> {
            val shown = nodes.filterIndexed { index, node -> !passing[index] && !typed(index) && FIELD_PARTS.none(node.resourceName::endsWith) }.mapNotNull(::textOf).distinct()
            return shown.filter { it !in errors }.ifEmpty { shown }
        }

        private fun chosen(index: Int): Boolean = generateSequence(index) { parents[it] }.takeWhile { it >= 0 }.any { NodeFlag.FLAG_SELECTED in nodes[it].flagsList }

        /** The node or one it is in takes a tap; the window's root does not count. */
        private fun control(index: Int): Boolean =
            generateSequence(index) { parents[it] }.takeWhile { it > 0 }.any { NodeFlag.FLAG_CLICKABLE in nodes[it].flagsList }

        private fun decor(node: ScreenNode) = node.resourceName in DECOR || SNACKBAR.any { node.resourceName.endsWith(it) }

        private fun end(index: Int): Int =
            (index + 1 until nodes.size).firstOrNull { nodes[it].depth <= nodes[index].depth } ?: nodes.size

        /** Drops a decor view with the anonymous containers that exist only to hold it. */
        private fun dropWithWrappers(index: Int) {
            var top = index
            while (parents[top] >= 0 && (parents[top] until end(parents[top])).none { other -> !decor(nodes[other]) && says(nodes[other]) }) {
                top = parents[top]
            }
            (top until end(top)).forEach { passing[it] = true }
        }

        private fun says(node: ScreenNode) = node.resourceName.isNotEmpty() || textOf(node) != null
    }
}

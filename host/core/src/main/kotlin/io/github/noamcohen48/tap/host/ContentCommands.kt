package io.github.noamcohen48.tap.host

/**
 * The device's `content` command: rows of a content provider, read and written as the ADB shell.
 *
 * The command exits 0 whatever happened, so success is told by its output. Failures name the
 * exception's type only: Android puts the row's values into some messages, and those are a test's
 * (or the user's) data. Commands that need no answer of each other go in one [run]: see
 * [ContentBatch].
 */
internal class ContentCommands(
    adb: Adb,
    private val serial: String,
    val user: Int,
    private val api: suspend () -> Int = { adb.apiLevel(serial) },
) {
    private val batch = ContentBatch(adb, serial)

    /** One row of a query: its `_id`, and the text of each asked column (null: SQL NULL). */
    data class Row(
        val id: Long,
        val values: Map<String, String?>,
    ) {
        operator fun get(column: String): String? = values[column]

        fun long(column: String): Long? = values[column]?.toLongOrNull()

        fun flag(column: String): Boolean = values[column] == "1"

        /** Whether each of [written] that this row was read with has its value. */
        fun has(written: Map<String, Any?>): Boolean =
            written.filterKeys(values::containsKey).all { (column, value) ->
                values[column].orEmpty() == if (value == null) "" else typed(value).second
            }
    }

    /** One command: what it does, for a failure, and its [columns] when it is a query. */
    class Command(
        val action: String,
        val arguments: List<String>,
        val columns: List<String>? = null,
    )

    /** Inserts one row; a null value of [values] is left out. */
    suspend fun insertion(
        what: String,
        uri: String,
        values: Map<String, Any?>,
    ): Command {
        val level = api()
        val bindings = values.filterValues { it != null }.flatMap { (column, value) -> listOf("--bind", binding(level, column, value!!)) }
        return command("add $what", "insert", uri, bindings)
    }

    /** Sets [values] in the rows matching [where]; null clears a column. */
    suspend fun change(
        what: String,
        uri: String,
        values: Map<String, Any?>,
        where: String,
    ): Command {
        val level = api()
        // Before Android 10 a value cannot be NULL, and apps show an empty text the same.
        val empty = if (level >= NULL_BINDINGS_API) Null else ""
        val bindings = values.flatMap { (column, value) -> listOf("--bind", binding(level, column, value ?: empty)) }
        return command("change $what", "update", uri, bindings + listOf("--where", where))
    }

    /** Deletes the rows matching [where]; matching none is no failure. */
    fun deletion(
        what: String,
        uri: String,
        where: String,
    ): Command = command("remove $what", "delete", uri, listOf("--where", where))

    /** Reads the rows matching [where], the highest `_id` first; [columns] must not repeat or name `_id`. */
    fun reading(
        what: String,
        uri: String,
        columns: List<String>,
        where: String? = null,
    ): Command {
        val condition = if (where == null) emptyList() else listOf("--where", where)
        return command("read $what", "query", uri, listOf("--projection", projection(columns)) + condition + listOf("--sort", "_id DESC"), columns)
    }

    private fun command(
        action: String,
        verb: String,
        uri: String,
        options: List<String>,
        columns: List<String>? = null,
    ) = Command(action, listOf(verb, "--uri", uri, "--user", user.toString()) + options, columns)

    /** Runs all of [commands] in order, whatever becomes of each, then fails for the first one refused. The rows of each query, in order. */
    suspend fun run(commands: List<Command>): List<List<Row>> {
        val outputs = batch.run(commands.map { it.arguments }, mutation = commands.any { it.columns == null })
        return commands.zip(outputs).mapNotNull { (command, result) ->
            val (exitCode, output) = result
            val refused = if (command.columns == null) FAILED.containsMatchIn(output) else !answered(output)
            if (exitCode != 0 || refused) throw refused(command.action, output)
            command.columns?.let {
                parseRows(output, it) ?: throw DeviceDataException(serial, "Android's answer on $serial is not readable: could not ${command.action}")
            }
        }
    }

    suspend fun query(
        what: String,
        uri: String,
        columns: List<String>,
        where: String? = null,
    ): List<Row> = run(listOf(reading(what, uri, columns, where))).single()

    /** A condition that the last [limit] rows matching [where] meet, or null when there is no row. */
    suspend fun last(
        limit: Int,
        what: String,
        uri: String,
        where: String? = null,
    ): String? {
        // A provider takes no LIMIT here on Android 11 and later, and the ids alone are short.
        val ids = query(what, uri, emptyList(), where)
        if (ids.isEmpty()) return null
        val from = "_id >= ${ids[minOf(limit, ids.size) - 1].id}"
        return if (where == null) from else "($where) AND $from"
    }

    private fun refused(
        action: String,
        output: String,
    ): DeviceDataException {
        val type = EXCEPTION.find(output)?.groupValues?.get(1)
        val why =
            when {
                "Could not find provider" in output -> "it has no such content provider"
                "when default account is set to cloud" in output ->
                    "its default account for new contacts is a cloud account, which allows no contacts on the device only; " +
                        "choose the device as the default in the Contacts app"
                type == "SecurityException" -> "it does not allow that to the ADB shell"
                else -> "it refused with ${type ?: "no reason"}"
            }
        return DeviceDataException(serial, "Android could not $action on $serial: $why")
    }

    /** An explicit SQL NULL, which a provider can tell from a column that is left out (API 29+). */
    data object Null

    companion object {
        private val FAILED = Regex("(?m)^(Error while accessing provider|\\[ERROR]|usage: adb shell content|Exception in thread)")
        private val EXCEPTION = Regex("(?m)^(?:[a-z]\\w*\\.)+(\\w+(?:Exception|Error))\\b")
        private const val NO_ROWS = "No result found."

        /**
         * `COLUMN:TYPE:VALUE`. API 30 and later split it at every `:` that a backslash does not
         * escape; before, all after the second `:` was the value and a backslash stood for itself.
         */
        fun binding(
            api: Int,
            column: String,
            value: Any,
        ): String {
            val (type, text) = typed(value)
            val escaped = if (api >= ESCAPED_BINDINGS_API) text.replace("\\", "\\\\").replace(":", "\\:") else text
            return "$column:$type:$escaped"
        }

        /** The type and text of [value] in a binding; a query prints the same text. */
        private fun typed(value: Any): Pair<String, String> =
            when (value) {
                is Int -> "i" to value.toString()
                is Long -> "l" to value.toString()
                is Boolean -> "i" to if (value) "1" else "0"
                is Null -> "n" to ""
                else -> "s" to value.toString()
            }

        const val ESCAPED_BINDINGS_API = 30

        /** `content` takes [Null] from here on. */
        const val NULL_BINDINGS_API = 29

        /**
         * The row's id around every column. `content query` prints `Row: 0 a=…, b=…` with no
         * quoting, so a value may hold anything that looks like the next column or row; the id
         * tells where each value really ends.
         */
        fun projection(columns: List<String>): String = (listOf("_id") + columns.flatMap { listOf(it, "_id") }).joinToString(":")

        private fun answered(output: String) = output.startsWith("Row: 0 ") || output.startsWith(NO_ROWS)

        /** Reads the output of a query for [projection] of [columns]; null when it is not that. */
        fun parseRows(
            output: String,
            columns: List<String>,
        ): List<Row>? {
            if (output.startsWith(NO_ROWS)) return emptyList()
            val rows = mutableListOf<Row>()
            var at = 0
            while (at < output.length) {
                val header = Regex("Row: ${rows.size} _id=(\\d+)").matchAt(output, at) ?: return null
                val id = header.groupValues[1]
                at = header.range.last + 1
                val values = mutableMapOf<String, String?>()
                columns.forEachIndexed { index, column ->
                    val label = ", $column="
                    if (!output.startsWith(label, at)) return null
                    val start = at + label.length
                    val last = index == columns.lastIndex
                    val mark = ", _id=$id"
                    val next = if (last) "$mark\nRow: ${rows.size + 1} _id=" else "$mark, ${columns[index + 1]}="
                    var end = output.indexOf(next, start)
                    if (end < 0 && last && output.endsWith(mark)) end = output.length - mark.length
                    if (end < start) return null
                    values[column] = output.substring(start, end).takeUnless { it == "NULL" }
                    at = end + mark.length
                }
                rows += Row(id.toLong(), values)
                if (at < output.length && output[at] == '\n') at++
            }
            return rows
        }
    }
}

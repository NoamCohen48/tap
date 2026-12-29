package io.github.noamcohen48.tap.host

/**
 * The device's `content` command over tables in memory, for the queries and changes
 * [DeviceData] makes. Rows added to [tables] by a test stand for the user's own.
 */
class FakeContent(
    private val state: FakeDeviceState,
) {
    val tables = mutableMapOf<String, MutableList<MutableMap<String, String?>>>()

    /** The answer instead of doing anything, by the start of the command, such as `insert content://sms`. */
    val refusals = mutableMapOf<String, String>()

    /** The installed driver's APK, whose program runs several commands at once; null: none installed. */
    var driverApk: String? = "/data/app/~~x==/$DRIVER_PACKAGE-y==/base.apk"

    /** Whether that driver has the program, which older ones lack. */
    var hasProgram = true
    private var nextId = 1

    /** Adds a row that this table's user made, and returns its id. */
    fun insert(
        table: String,
        vararg values: Pair<String, String?>,
    ): Int {
        val id = nextId++
        tables.getOrPut(table) { mutableListOf() } += (mapOf("_id" to id.toString(), "deleted" to "0") + values).toMutableMap()
        return id
    }

    fun rows(table: String): List<Map<String, String?>> = tables[table].orEmpty()

    fun answer(command: String): Adb.Result? {
        if (command == "shell pm path $DRIVER_PACKAGE") return driverApk?.let { ok("package:$it") } ?: Adb.Result(1, "")
        if (command.startsWith("shell content ")) return answer(words(command.removePrefix("shell content ")))
        if (ContentBatch.ENTRY !in command) return null
        if (!hasProgram) return Adb.Result(1, "Error: could not find class")
        val arguments = words(command.removePrefix("shell ")).let { it.drop(it.indexOf(ContentBatch.ENTRY) + 1) }
        val mark = arguments.first()
        val outputs = mutableListOf<MutableList<String>>()
        for (word in arguments) if (word == mark) outputs += mutableListOf<String>() else outputs.last() += word
        return ok("$mark\n" + outputs.joinToString("") { "${answer(it)!!.output}\n\n$mark\n" })
    }

    private fun answer(words: List<String>): Adb.Result? {
        val verb = words[0]
        val options = words.drop(1).chunked(2).groupBy({ it[0] }, { it[1] })
        val table = options["--uri"]?.single()?.removePrefix("content://")?.substringBefore('?') ?: return null
        if (table.startsWith("media/")) return null
        refusals.entries.firstOrNull { "$verb content://$table".startsWith(it.key) }?.let { return ok(it.value) }
        val matching = view(table).filter { matches(it, options["--where"]?.single()) }
        return ok(
            when (verb) {
                "insert" -> insertBound(table, options["--bind"].orEmpty())
                "update" -> updateBound(table, matching, options["--bind"].orEmpty())
                "delete" -> "".also { matching.forEach { delete(table, it) } }
                "query" -> print(matching.sortedByDescending { it.getValue("_id")!!.toInt() }, options.getValue("--projection").single().split(':'))
                else -> return null
            },
        )
    }

    /** The rows of [table] as Android shows them, some joined with another table. */
    private fun view(table: String): List<MutableMap<String, String?>> =
        when (table) {
            "com.android.contacts/raw_contact_entities" ->
                rows("com.android.contacts/raw_contacts").flatMap { raw ->
                    val details = rows("com.android.contacts/data").filter { it["raw_contact_id"] == raw["_id"] }
                    details.ifEmpty { listOf(emptyMap()) }.map { (it + raw + ("data_id" to it["_id"])).toMutableMap() }
                }
            "com.android.calendar/events" ->
                tables[table].orEmpty().onEach { event ->
                    val calendar = rows("com.android.calendar/calendars").firstOrNull { it["_id"] == event["calendar_id"] }
                    event["calendar_displayName"] = calendar?.get("calendar_displayName")
                }
            else -> tables[table].orEmpty()
        }

    private fun insertBound(
        table: String,
        bindings: List<String>,
    ): String {
        // Android accepts a text message from anyone, and drops it unless the sender may write them.
        if (table == "sms" && state.values[SHELL_WRITE_SMS] != "allow") return ""
        insert(table, *(bound(bindings) ?: return USAGE).toTypedArray())
        return ""
    }

    private fun updateBound(
        table: String,
        rows: List<Map<String, String?>>,
        bindings: List<String>,
    ): String {
        if (table == "sms" && state.values[SHELL_WRITE_SMS] != "allow") return ""
        val values = bound(bindings) ?: return USAGE
        rows.forEach { row -> tables.getValue(table).single { it === row } += values }
        return ""
    }

    /** Null when `content` would not understand one of [bindings]. */
    private fun bound(bindings: List<String>): List<Pair<String, String?>>? =
        bindings.map { binding ->
            val parts = if (state.apiLevel >= 30) binding.split(Regex("(?<!\\\\):")) else binding.split(':', limit = 3)
            if (parts.size != 3 || (parts[1] == "n" && state.apiLevel < 29)) return null
            val text = if (state.apiLevel >= 30) parts[2].replace(Regex("\\\\(.)"), "$1") else parts[2]
            parts[0] to text.takeUnless { parts[1] == "n" }
        }

    private fun delete(
        table: String,
        row: Map<String, String?>,
    ) {
        if (table == "sms" && state.values[SHELL_WRITE_SMS] != "allow") return
        tables.getValue(table).removeIf { it === row }
        val children =
            when (table) {
                "com.android.contacts/raw_contacts" -> "com.android.contacts/data" to "raw_contact_id"
                "com.android.calendar/calendars" -> "com.android.calendar/events" to "calendar_id"
                "com.android.calendar/events" -> "com.android.calendar/reminders" to "event_id"
                else -> return
            }
        tables[children.first].orEmpty().filter { it[children.second] == row["_id"] }.forEach { delete(children.first, it) }
    }

    private fun print(
        rows: List<Map<String, String?>>,
        columns: List<String>,
    ): String =
        if (rows.isEmpty()) {
            "No result found."
        } else {
            rows.mapIndexed { index, row -> "Row: $index " + columns.joinToString { "$it=${row[it] ?: "NULL"}" } }.joinToString("\n")
        }

    /** The conditions Tap writes, joined by AND. */
    private fun matches(
        row: Map<String, String?>,
        where: String?,
    ): Boolean {
        var rest = where.orEmpty().replace("(deleted = 0)", "deleted = 0")
        for ((pattern, holds) in CONDITIONS) {
            for (found in pattern.findAll(rest)) {
                val (column, first) = found.destructured
                if (!holds(row[column], first, found.groupValues.getOrElse(3) { "" })) return false
            }
            rest = pattern.replace(rest, "")
        }
        check(rest.replace(Regex("AND|[()]"), "").isBlank()) { "a condition this fake does not know: $where" }
        return true
    }

    private companion object {
        const val USAGE = "usage: adb shell content [subcommand] [options]"
        val CONDITIONS: List<Pair<Regex, (String?, String, String) -> Boolean>> =
            listOf(
                Regex("(\\w+) BETWEEN (\\d+) AND (\\d+)") to { value, from, to -> value!!.toInt() in from.toInt()..to.toInt() },
                Regex("(\\w+) IN \\(([^)]*)\\)") to { value, list, _ -> "'$value'" in list.split(", ") },
                Regex("(\\w+) LIKE '([^']*)%'") to { value, prefix, _ -> value?.startsWith(prefix) == true },
                Regex("(\\w+) = '([^']*)'") to { value, wanted, _ -> value == wanted },
                Regex("(\\w+) >= (\\d+)") to { value, least, _ -> value!!.toInt() >= least.toInt() },
                Regex("(\\w+) = (\\d+)") to { value, wanted, _ -> value == wanted },
            )

        /** Splits a command as the device's shell does, for what [shellQuote] writes. */
        fun words(command: String): List<String> {
            val words = mutableListOf<String>()
            val word = StringBuilder()
            var quoted = false
            var index = 0
            while (index < command.length) {
                val char = command[index]
                when {
                    char == '\'' -> quoted = !quoted
                    quoted -> word.append(char)
                    char == '\\' -> word.append(command[++index])
                    char == ' ' -> words += word.toString().also { word.clear() }
                    else -> word.append(char)
                }
                index++
            }
            return words + word.toString()
        }
    }
}

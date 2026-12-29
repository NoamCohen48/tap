package io.github.noamcohen48.tap.host

internal const val CONTENT_WRITE_API = 26
internal const val TEXT_MESSAGES_API = 29
internal const val CALL_LOG_API = 31

/** The app operation that lets the ADB shell change text messages, as Android does the default SMS app. */
internal const val SHELL_WRITE_SMS = "appop:com.android.shell/WRITE_SMS"

private const val SYNC_ADAPTER = "caller_is_syncadapter=true"

/** The account of the calendars Tap makes. Android keeps the calendars of a `LOCAL` account that no app owns. */
internal const val CALENDAR_ACCOUNT = "Tap"
internal const val CALENDAR_AS_OWNER = "$SYNC_ADAPTER&account_name=$CALENDAR_ACCOUNT&account_type=LOCAL"

/**
 * Where the rows of one kind live, and the column that tells which of them a session added. The
 * column is one that apps do not show, holds any text, and survives an edit by another app.
 * Removing [uri]'s marked rows removes all that belongs to them.
 */
enum class DeviceDataStore(
    val key: String,
    val label: String,
    val uri: String,
    val removeUri: String,
    val marker: String,
    val api: Int,
) {
    /**
     * Raw contacts: removing one drops its details and takes it out of a contact Android merged it
     * into, which stays. As a sync adapter, or Android could keep a "deleted" row for a sync.
     */
    CONTACTS(
        "contacts", "contacts",
        "content://com.android.contacts/raw_contacts", "content://com.android.contacts/raw_contacts?$SYNC_ADAPTER",
        "sourceid", CONTENT_WRITE_API,
    ),

    /** Whole calendars, with their events and reminders: Tap adds events only to calendars it made. */
    CALENDARS(
        "calendars", "the calendar",
        "content://com.android.calendar/calendars", "content://com.android.calendar/calendars?$CALENDAR_AS_OWNER",
        "cal_sync1", CONTENT_WRITE_API,
    ),

    /** The marker is the app that screened a blocked call: dialers read it for blocked calls only, and only with a name. */
    CALLS(
        "calls", "the call log",
        "content://call_log/calls", "content://call_log/calls",
        "call_screening_component_name", CALL_LOG_API,
    ),

    /** The marker is the service centre's number; the row's `creator` is not free: Android sets it. */
    MESSAGES(
        "messages", "text messages",
        "content://sms", "content://sms",
        "service_center", TEXT_MESSAGES_API,
    ),
    ;

    /** The rows one session added, by its [token]. */
    fun marked(token: String): String = "$marker LIKE '${prefix(token)}%'"

    companion object {
        val TOKEN = Regex("[0-9a-f]{12}")

        /** Every marker of a session starts with this; a count follows. */
        fun prefix(token: String): String = "tap-$token-"
    }
}

/** By key id: `present` while its session still has rows on the device, else null. */
internal suspend fun Adb.readDeviceData(
    serial: String,
    keys: List<StateKey.DeviceData>,
): Map<String, String?> =
    keys
        .groupBy { it.user }
        .flatMap { (user, own) ->
            val content = ContentCommands(this, serial, user)
            val rows = content.run(own.map { content.reading(it.store.label, it.store.uri, emptyList(), it.store.marked(it.token)) })
            own.zip(rows) { key, left -> key.id to if (left.isEmpty()) null else "present" }
        }.toMap()

/** Removes every row the sessions of [keys] added. */
internal suspend fun Adb.removeDeviceData(
    serial: String,
    keys: List<StateKey.DeviceData>,
) {
    // Without it Android accepts the removal and ignores it. The saved mode is restored after this.
    if (keys.any { it.store == DeviceDataStore.MESSAGES }) state.write(serial, SHELL_WRITE_SMS, "allow")
    for ((user, own) in keys.groupBy { it.user }) {
        val content = ContentCommands(this, serial, user)
        content.run(own.map { content.deletion(it.store.label, it.store.removeUri, it.store.marked(it.token)) })
    }
}

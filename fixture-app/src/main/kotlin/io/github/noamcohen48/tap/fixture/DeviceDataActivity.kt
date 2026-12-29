package io.github.noamcohen48.tap.fixture

import android.app.Activity
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Telephony
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The newest contacts, coming events, calls and text messages, as any app reads them. The test grants the permissions. */
class DeviceDataActivity : Activity() {
    override fun onResume() {
        super.onResume()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val lines = contacts() + events() + calls() + messages() + "End of device data"
        lines.forEach { line -> list.addView(TextView(this).apply { text = line }) }
        // Clear of the status bar, which would hide the first line from accessibility.
        setContentView(
            ScrollView(this).apply {
                fitsSystemWindows = true
                addView(list)
            },
        )
    }

    private fun contacts(): List<String> {
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val columns = arrayOf(ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.Contacts.STARRED)
        return rows(phone, columns) { "Contact: ${it.getString(0)}, ${it.getString(1)}${if (it.getInt(2) == 1) ", favorite" else ""}" }
    }

    /** Instances, so an event that repeats shows once for each time. */
    private fun events(): List<String> {
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("$now").appendPath("${now + MONTH_MS}").build()
        return rows(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.CALENDAR_DISPLAY_NAME), CalendarContract.Instances.BEGIN) {
            "Event: ${it.getString(0)} in ${it.getString(1)}"
        }
    }

    private fun calls(): List<String> =
        rows(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION)) {
            "Call: ${it.getString(0)}, type ${it.getInt(1)}, ${it.getInt(2)} s"
        }

    private fun messages(): List<String> =
        rows(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY)) { "Message: ${it.getString(0)}: ${it.getString(1)}" }

    private fun rows(
        uri: Uri,
        columns: Array<String>,
        order: String = "_id DESC",
        line: (Cursor) -> String,
    ): List<String> =
        try {
            contentResolver.query(uri, columns, null, null, order).use { cursor ->
                buildList { while (cursor != null && size < MOST_ROWS && cursor.moveToNext()) add(line(cursor)) }
            }
        } catch (_: SecurityException) {
            listOf("Not allowed: ${uri.authority}")
        }

    private companion object {
        const val MOST_ROWS = 5
        const val MONTH_MS = 30L * 24 * 60 * 60 * 1000
    }
}

package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContentCommandsTest {
    @Test fun `a value that looks like the next column or row is still read as one value`() {
        val note = "a, _id=9, data2=x\nRow: 1 _id=4, data1=b"
        val output = "Row: 0 _id=3, data1=$note, _id=3, data2=NULL, _id=3\nRow: 1 _id=2, data1=, _id=2, data2=NULLS, _id=2"
        val rows = ContentCommands.parseRows(output, listOf("data1", "data2"))
        assertEquals(
            listOf(
                ContentCommands.Row(3, mapOf("data1" to note, "data2" to null)),
                ContentCommands.Row(2, mapOf("data1" to "", "data2" to "NULLS")),
            ),
            rows,
        )
    }

    @Test fun `no rows, ids only, and output that is no rows`() {
        assertEquals(emptyList(), ContentCommands.parseRows("No result found.", listOf("a")))
        assertEquals(listOf(7L, 5L), ContentCommands.parseRows("Row: 0 _id=7\nRow: 1 _id=5", emptyList())?.map { it.id })
        assertNull(ContentCommands.parseRows("Row: 0 _id=7, b=1, _id=7", listOf("a")))
        assertNull(ContentCommands.parseRows("Row: 0 _id=7, a=1", listOf("a")))
        assertNull(ContentCommands.parseRows("Row: 1 _id=7", emptyList()))
    }

    @Test fun `colons and backslashes are escaped from Android 11 on`() {
        assertEquals("data1:s:a:b\\c", ContentCommands.binding(29, "data1", "a:b\\c"))
        assertEquals("data1:s:a\\:b\\\\c", ContentCommands.binding(30, "data1", "a:b\\c"))
        assertEquals("starred:i:1", ContentCommands.binding(34, "starred", true))
        assertEquals("date:l:5", ContentCommands.binding(34, "date", 5L))
        assertEquals("account_name:n:", ContentCommands.binding(34, "account_name", ContentCommands.Null))
    }

    @Test fun `a refusal names the reason and never the data`() =
        runBlocking<Unit> {
            suspend fun refusal(output: String): String {
                val adb = FakeAdb().apply { responder = { _, command -> if ("pm path" in command) Adb.Result(1, "") else ok(output) } }
                val content = ContentCommands(adb, "s", 0) { 34 }
                return assertFailsWith<DeviceDataException> { content.run(listOf(content.insertion("a contact", "content://x", mapOf("data1" to "secret")))) }.message!!
            }
            val header = "Error while accessing provider:x\n"
            assertTrue("does not allow that to the ADB shell" in refusal("${header}java.lang.SecurityException: Permission Denial: secret"))
            assertTrue("no such content provider" in refusal("${header}java.lang.IllegalStateException: Could not find provider: x"))
            assertTrue("cloud account" in refusal("${header}java.lang.IllegalArgumentException: Cannot add contacts to local or SIM accounts when default account is set to cloud"))
            val other = refusal("${header}android.database.sqlite.SQLiteException: near \"secret\"")
            assertTrue("SQLiteException" in other)
            assertFalse("secret" in other)
        }

    @Test fun `a query Android refuses is a failure, not an empty answer`() =
        runBlocking<Unit> {
            for (output in listOf("Error while accessing provider:sms\njava.lang.SecurityException: no", "")) {
                val adb = FakeAdb().apply { responder = { _, command -> if ("pm path" in command) Adb.Result(1, "") else ok(output) } }
                assertFailsWith<DeviceDataException> { ContentCommands(adb, "s", 0).query("text messages", "content://sms", emptyList()) }
            }
        }

    @Test fun `commands that do not fit one command line go in several, all in order`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            val launches = mutableListOf<String>()
            val adb =
                FakeAdb().apply {
                    responder = { _, command ->
                        if (ContentBatch.ENTRY in command) launches += command
                        state.answer(command)
                    }
                }
            val content = ContentCommands(adb, "s", 0) { 34 }
            val long = "'".repeat(10_000)
            content.run(List(5) { content.insertion("a row", "content://x", mapOf("n" to it, "text" to long)) })
            assertEquals(listOf("0", "1", "2", "3", "4"), state.content.rows("x").map { it["n"] })
            assertEquals(3, launches.size)
        }

    @Test fun `a program that ends in the middle is a failure, and nothing runs twice`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            val adb = FakeAdb()
            adb.responder = { _, command ->
                state.answer(command)?.let { if (ContentBatch.ENTRY in command) ok(it.output.trim().substringBeforeLast('\n')) else it }
            }
            val content = ContentCommands(adb, "s", 0) { 34 }
            assertFailsWith<DeviceDataException> { content.run(List(2) { content.insertion("a row", "content://x", mapOf("n" to it)) }) }
            assertEquals(2, state.content.rows("x").size)
        }
}

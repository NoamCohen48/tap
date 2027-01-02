package io.github.noamcohen48.tap.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TapLogTest {
    @get:Rule val folder = TemporaryFolder()

    @Before fun openLog() = TapLog.open(folder.newFile())

    @Test
    fun leavesOutCredentialsAndAddresses() {
        TapLog.fail("chatgpt", "Signing in", IllegalStateException(
            """Bearer abc.def {"access_token":"tok-1","refresh_token": "tok-2"} eyJhbGci.eyJzdWIi.c2ln sk-live-9 API key provided: opaque-5. dana@example.com""",
        ))
        val log = TapLog.text()
        for (secret in listOf("abc.def", "tok-1", "tok-2", "eyJ", "c2ln", "sk-live", "opaque-5", "dana")) assertFalse(log, secret in log)
        assertTrue(log, "Signing in FAILED" in log && "java.lang.IllegalStateException" in log)
    }

    @Test
    fun keepsTheNewestEntriesWhole() {
        repeat(5_000) { TapLog.add("phone", "entry $it ${"x".repeat(60)}") }
        val lines = TapLog.text().trimEnd().lines()
        assertTrue("${lines.size}", lines.size in 500..3_000)
        assertTrue(lines.last(), "entry 4999 " in lines.last())
        assertEquals(emptyList<String>(), lines.filterNot { Regex("\\d\\d-\\d\\d .* phone: entry \\d+ x+").matches(it) })
    }
}

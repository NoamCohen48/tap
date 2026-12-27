package io.github.noamcohen48.tap.daemon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LogRedactorTest {
    private val redactor = LogRedactor()

    @Test
    fun `the secrets of two devices are hidden whole whichever comes first`() {
        val short = LogRedactor().apply { literal("horse") }
        val long = LogRedactor().apply { literal("correct horse battery") }
        for (order in listOf(listOf(short, long), listOf(long, short))) {
            assertEquals("typed <redacted>.", LogRedactor.redact("typed correct horse battery.", order))
        }
    }

    @Test
    fun `auth headers lose their value and keep their name`() {
        assertEquals("Authorization: <redacted>", redactor.redact("Authorization: Bearer abc.def.ghi"))
        assertEquals("--> Cookie: <redacted>", redactor.redact("--> Cookie: session=1; theme=dark"))
        assertEquals("x-api-key=<redacted>", redactor.redact("x-api-key=k_live_123"))
    }

    @Test
    fun `secret values in parameters and json are redacted up to their end`() {
        assertEquals("GET /login?user=noam&password=<redacted>&next=home", redactor.redact("GET /login?user=noam&password=hunter2&next=home"))
        assertEquals("""{"access_token": "<redacted>", "ttl": 60}""", redactor.redact("""{"access_token": "abc123", "ttl": 60}"""))
        assertEquals("apiKey=<redacted>, retries=3", redactor.redact("apiKey=abcdef, retries=3"))
    }

    @Test
    fun `a quoted secret is redacted up to its closing quote`() {
        val cases =
            mapOf(
                """{"password":"correct horse battery staple","user":"noam"}""" to """{"password":"<redacted>","user":"noam"}""",
                """{"token":"ab&cd,ef;gh}ij", "ttl": 60}""" to """{"token":"<redacted>", "ttl": 60}""",
                """{"secret":"say \"hi\" now","n":1}""" to """{"secret":"<redacted>","n":1}""",
                """{'password': 'a b', 'n': 1}""" to """{'password': '<redacted>', 'n': 1}""",
                """password = "a b" done""" to """password = "<redacted>" done""",
                """body: "{\"password\":\"a \\\"b\\\" c\",\"n\":1}" done""" to """body: "{\"password\":\"<redacted>\",\"n\":1}" done""",
                """{"password":"cut off in the mid""" to """{"password":"<redacted>""",
                """{"password":"","n":"1 2"}""" to """{"password":"","n":"1 2"}""",
            )
        for ((text, redacted) in cases) {
            assertEquals(redacted, redactor.redact(text))
            assertEquals(redacted, redactor.redact(redacted), "stored text is redacted again when it is read")
        }
        assertEquals("""{"password":"<redacted>"}""", redactor.redact("""{"password":"${"a \\\" ".repeat(50_000)}"}"""))
    }

    @Test
    fun `bearer tokens and json web tokens are redacted wherever they stand`() {
        assertEquals("sent bearer <redacted> to server", redactor.redact("sent bearer abcdefgh12345 to server"))
        assertEquals("jwt <redacted> ok", redactor.redact("jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.c2lnbmF0dXJl ok"))
    }

    @Test
    fun `ordinary lines are left as they are`() {
        val line = "onPayClicked: order 42 for the tokenizer at 12:01, password field focused"

        assertEquals(line, redactor.redact(line))
    }

    @Test
    fun `a caller pattern replaces its match or only its first group`() {
        redactor.add(listOf("""card \d{4}""", """order=(\w+)"""))

        assertEquals("paid with <redacted>, order=<redacted> done", redactor.redact("paid with card 4242, order=A17 done"))
    }

    @Test
    fun `a sensitive value is redacted literally and a short one is ignored`() {
        redactor.literal("s3cr3t-pin")
        redactor.literal("12")

        assertEquals("typed <redacted> into field 12", redactor.redact("typed s3cr3t-pin into field 12"))
    }

    @Test
    fun `a sensitive value that is the name of a secret does not leave the secret readable`() {
        redactor.literal("password")
        redactor.literal("word")

        assertEquals("<redacted>=<redacted>&n=1", redactor.redact("password=hunter2&n=1"))
    }

    @Test
    fun `sensitive values that overlap are hidden whole`() {
        redactor.literal("abcdef")
        redactor.literal("defghi")
        redactor.add(listOf("""(?=([0-9]{4}))"""))

        assertEquals("x <redacted> y", redactor.redact("x abcdefghi y"))
        assertEquals("card <redacted>, 123", redactor.redact("card 123456, 123"))
    }

    @Test
    fun `a longer name that ends in the name of a secret marks one too`() {
        for (name in listOf(
            "accessToken", "client_secret", "clientSecret", "user_password", "newPassword", "refresh-token", "X-Session-Id", "googleApiKey", "PASSWD",
        )) {
            assertEquals("$name=<redacted>&n=1", redactor.redact("$name=abc123&n=1"))
            assertEquals("""{"$name":"<redacted>"}""", redactor.redact("""{"$name":"a b"}"""))
        }
        for (line in listOf("tokenizer=fast", "maxTokens=512", "passwordless=yes", "secretary: Kim")) assertEquals(line, redactor.redact(line))
    }

    @Test
    fun `an unusable pattern is refused and adds nothing`() {
        assertFailsWith<InvalidRedactionException> { redactor.add(listOf("""ok\d""", "(unclosed")) }
        assertFailsWith<InvalidRedactionException> { redactor.add(listOf("x*")) }
        assertFailsWith<InvalidRedactionException> { redactor.add(List(LogRedactor.MAX_PATTERNS + 1) { "p$it" }) }

        assertEquals("ok1", redactor.redact("ok1"))
    }

    @Test
    fun `a text there is no room to hide is refused, not left readable`() {
        repeat(LogRedactor.MAX_LITERALS) { redactor.literal("secret-$it") }
        redactor.literal("secret-0")

        assertFailsWith<InvalidRedactionException> { redactor.literal("one-too-many") }
        assertEquals("<redacted>", redactor.redact("secret-0"))
    }
}

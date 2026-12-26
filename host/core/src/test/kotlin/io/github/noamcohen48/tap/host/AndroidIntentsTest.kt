package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidComponent
import io.github.noamcohen48.tap.api.v1.AndroidIntent
import io.github.noamcohen48.tap.api.v1.AndroidIntentFlag
import io.github.noamcohen48.tap.api.v1.IntentExtra
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidIntentsTest {
    @Test fun `shell quoting keeps hostile extras within a single token`() {
        val hostile = "-\$" + "(printf injected) 'quoted'\nnext"
        val intent = AndroidIntent.newBuilder().setAction("android.intent.action.SEND")
            .addExtras(IntentExtra.newBuilder().setKey("--es").setStringValue(hostile))
            .build()
        val args = intent.checkedArguments(AndroidIntentCommand.ACTIVITY)
        val process = ProcessBuilder("sh", "-c", "printf '%s\\000' " + args.joinToString(" ", transform = ::shellQuote)).start()
        val received = process.inputStream.readBytes().decodeToString().split('\u0000').dropLast(1)
        assertEquals(0, process.waitFor())
        assertEquals(args, received)
        assertEquals(listOf("--es", "--es", hostile), received.takeLast(3))
        assertFailsWith<IllegalArgumentException> {
            AndroidIntent.newBuilder().setAction("-n").build().checkedArguments(AndroidIntentCommand.ACTIVITY)
        }
    }

    @Test fun `transport loss after invocation does not replay and hides command payload`() = runBlocking<Unit> {
        val commands = mutableListOf<List<String>>()
        val adb = Adb("fake-adb", ProcessStarter {
            commands += it
            FakeProcess("error: device offline", exitCode = 1)
        })
        val failure = assertFailsWith<AndroidSystemIndeterminateException> {
            adb.systemShell("SERIAL", listOf("am", "broadcast", "--es", "secret", "top secret"), mutation = true)
        }
        assertEquals(listOf("fake-adb", "-s", "SERIAL", "shell"), commands.single().take(4))
        assertFalse(failure.message.orEmpty().contains("top secret"))
    }

    @Test fun `remote nonzero stop status is distinct from transport loss`() = runBlocking<Unit> {
        val adb = Adb("fake-adb", ProcessStarter { command ->
            val marker = Regex("TAP-ANDROID-[0-9a-f-]+:").find(command.last())!!.value
            FakeProcess("Stopping service: Intent { cmp=test.app/.Fixture }\nService stopped\n\n${marker}255\n")
        })
        val result = adb.systemShell("SERIAL", listOf("am", "stopservice", "-n", "test.app/.Fixture"), mutation = true)
        assertEquals(255, result.exitCode)
        assertTrue(AndroidIntentReplies.stopService(result))
    }

    @Test fun `activity and broadcast errors do not echo the intent`() {
        val denied = assertFailsWith<AndroidSystemException> {
            AndroidIntentReplies.broadcast(Adb.Result(255, "java.lang.SecurityException: Permission Denial: content://secret"))
        }
        assertFalse(denied.message.orEmpty().contains("content:"))
        val unresolved = assertFailsWith<AndroidSystemException> {
            AndroidIntentReplies.activity(Adb.Result(0, "Error: Activity not started, unable to resolve Intent { dat=secret }"), "SERIAL")
        }
        assertEquals("No Android activity can handle the intent", unresolved.message)
        val chooser = AndroidIntentReplies.activity(Adb.Result(0, "Status: ok\nActivity: android/com.android.internal.app.ResolverActivity"), "SERIAL")
        assertEquals("android", chooser.activity.packageName)
    }

    @Test fun `flags require an appropriate command and URI`() {
        val intent = AndroidIntent.newBuilder()
            .setComponent(AndroidComponent.newBuilder().setPackageName("test.app").setClassName(".Fixture"))
            .addFlags(AndroidIntentFlag.ANDROID_INTENT_FLAG_GRANT_READ_URI_PERMISSION)
        assertFailsWith<IllegalArgumentException> { intent.build().checkedArguments(AndroidIntentCommand.ACTIVITY) }
        intent.setDataUri("content://test.app/images/42")
        assertTrue("--grant-read-uri-permission" in intent.build().checkedArguments(AndroidIntentCommand.ACTIVITY))
        assertFailsWith<IllegalArgumentException> { intent.build().checkedArguments(AndroidIntentCommand.STOP_SERVICE) }
    }
}

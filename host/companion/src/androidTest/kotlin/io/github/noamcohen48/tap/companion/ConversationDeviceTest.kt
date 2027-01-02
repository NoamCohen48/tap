package io.github.noamcohen48.tap.companion

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.noamcohen48.tap.companion.voice.AssistantOverlay
import io.github.noamcohen48.tap.companion.voice.Conversation
import io.github.noamcohen48.tap.companion.voice.Hearing
import io.github.noamcohen48.tap.companion.voice.Listener
import io.github.noamcohen48.tap.companion.voice.SpeechInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The card over another app, with a scripted voice in place of the microphone. */
@RunWith(AndroidJUnit4::class)
class ConversationDeviceTest {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val runtime = instrumentation.targetContext.applicationContext as CompanionApplication
    private val states = mutableListOf<WakeState>()
    private var cancelled = false
    private lateinit var overlay: AssistantOverlay

    @Before
    fun setUp() = runBlocking<Unit> {
        shell("appops set ${runtime.packageName} SYSTEM_ALERT_WINDOW allow")
        withTimeout(5_000) { while (!Settings.canDrawOverlays(runtime)) delay(50) }
        runtime.voice.listener = Listener.BUILT_IN
        runtime.voice.speaks = false
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        // Not Android Settings: it hides the windows of other apps.
        runtime.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        overlay = AssistantOverlay(runtime) { cancelled = true }
    }

    @After
    fun tearDown() {
        overlay.hide()
        runtime.voice.speaks = true
    }

    @Test
    fun theConversationGoesOnUntilByeTap() = runBlocking<Unit> {
        val voice = Voice()
        val requests = mutableListOf<String>()
        val held = async(Dispatchers.Default) {
            conversation(voice) { said, _, _ -> requests += said; "Done: $said" }.hold()
        }
        voice.say("open messages")
        awaitNode("Done: open messages")
        voice.say("now the clock")
        awaitNode("Done: now the clock")
        assertTrue(screenIsKeptOn())
        voice.say("Bye, Tap!")
        assertEquals("Done: now the clock", withTimeout(5_000) { held.await() })
        assertEquals(listOf("open messages", "now the clock"), requests)
        assertNull(ownWindow())
        assertFalse(screenIsKeptOn())
    }

    @Test
    fun tapHearsMoreWhileItWorksAndCanBeStopped() = runBlocking<Unit> {
        val voice = Voice()
        val working = Channel<String>(Channel.UNLIMITED)
        val held = async(Dispatchers.Default) {
            conversation(voice) { said, more, talk ->
                talk.step("Opening Messages")
                working.send(said)
                working.send(more.receive())
                awaitCancellation()
            }.hold()
        }
        voice.say("write to dana")
        assertEquals("write to dana", working.receive())
        voice.say("no, to noa")
        assertEquals("no, to noa", withTimeout(5_000) { working.receive() })
        voice.say("stop")
        awaitNode(runtime.getString(R.string.task_stopped))
        voice.say("bye")
        withTimeout(5_000) { held.await() }
    }

    @Test
    fun aQuestionTakesASpokenOrATappedAnswer() = runBlocking<Unit> {
        val voice = Voice()
        val held = async(Dispatchers.Default) {
            conversation(voice) { _, _, talk -> "You chose ${talk.ask(QUESTION, OPTIONS)}" }.hold()
        }
        voice.say("write to dana")
        awaitNode("Dana Cohen")
        capture("asking")
        touch("Dana Cohen")
        awaitNode("You chose Dana Cohen")
        voice.say("again")
        awaitNode(QUESTION)
        voice.say("Dana Levi")
        awaitNode("You chose Dana Levi")
        voice.say("ביי טאפ") // As a phone set to Hebrew writes it.
        withTimeout(5_000) { held.await() }
        assertTrue(WakeState.ASKING in states)
    }

    @Test
    fun theWorkingBubbleTakesNoTouches() = runBlocking<Unit> {
        overlay.asking(QUESTION, OPTIONS) {}
        awaitNode(QUESTION)
        overlay.working("Opening Messages")
        capture("working")
        overlay.partial("and tell her i am late")
        capture("talking")
        overlay.waiting(runtime.getString(R.string.voice_waiting))
        capture("waiting")
        // The driver refuses taps under any window listed here, so the bubble must not be.
        assertNull(ownWindow())
    }

    @Test
    fun aPhoneThatCannotBeUsedIsSaidAtOnceAndStaysReadable() = runBlocking<Unit> {
        val held = async(Dispatchers.Default) {
            conversation(Voice(), object : Assistant {
                override suspend fun ready() = error(NO_PHONE)
                override suspend fun answer(said: String, more: kotlinx.coroutines.channels.ReceiveChannel<String>, talk: AssistantTalk) = said
            }).hold()
        }
        awaitNode(NO_PHONE) // Nobody said anything yet.
        delay(1_500)
        awaitNode(NO_PHONE)
        assertEquals(NO_PHONE, withTimeout(15_000) { held.await() })
        assertNull(ownWindow())
    }

    @Test
    fun theCardSaysWhenAnotherAppHasTheMicrophone() = runBlocking<Unit> {
        val notice = runtime.getString(R.string.card_muted)
        overlay.listening()
        overlay.hearing(true)
        overlay.muted(true)
        awaitNode(notice)
        capture("muted")
        overlay.waiting(runtime.getString(R.string.voice_waiting))
        capture("muted-waiting")
        overlay.muted(false)
        overlay.listening()
        awaitNode(runtime.getString(R.string.card_say_it))
        assertNull(ownWindow()?.root?.let { find(it, notice) })
    }

    @Test
    fun theCardCanCancel() = runBlocking<Unit> {
        overlay.listening()
        overlay.hearing(true)
        repeat(9) { overlay.level(listOf(.2f, .5f, .8f, .4f, .7f, .9f, .5f, .3f, .2f)[it]) }
        overlay.partial("tell dana i’m running ten minutes late")
        awaitNode("tell dana i’m running ten minutes late")
        capture("listening")
        touch(runtime.getString(R.string.card_stop))
        withTimeout(2_000) { while (!cancelled) delay(20) }
    }

    /** Says each line as one utterance, as a recognizer would. */
    private class Voice : SpeechInput {
        private val lines = Channel<String>(Channel.UNLIMITED)
        fun say(line: String) { lines.trySend(line) }
        override suspend fun hear(hearing: Hearing): String = lines.receive().also(hearing::partial)
    }

    private fun conversation(voice: SpeechInput, assistant: Assistant) = Conversation(
        runtime, overlay, voice, phoneReady = { true }, update = { states += it }, assistant = { assistant },
    )

    /** A real touch, which reaches the card only if its window takes one there. */
    private suspend fun touch(text: String) {
        val bounds = Rect().also(awaitNode(text)::getBoundsInScreen)
        shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
    }

    private fun ownWindow(): AccessibilityWindowInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.windows.firstOrNull { it.root?.packageName == runtime.packageName }
    }

    private suspend fun awaitNode(text: String): AccessibilityNodeInfo = withTimeout(8_000) {
        while (true) {
            ownWindow()?.root?.let { find(it, text) }?.let { return@withTimeout it }
            delay(50)
        }
        @Suppress("UNREACHABLE_CODE") error(text)
    }

    private fun find(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
        return (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let { find(it, text) } }
    }

    /** Kept in the app's files for a person to look at. */
    private suspend fun capture(name: String) {
        delay(400) // The card fades in.
        File(runtime.filesDir, "$name.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    /** Of the locks held now; the same output also has a history. */
    private fun screenIsKeptOn() = Regex("SCREEN_BRIGHT_WAKE_LOCK +'AskTap:conversation'").containsMatchIn(shellText("dumpsys power"))

    private fun shellText(command: String) = android.os.ParcelFileDescriptor
        .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()

    private companion object {
        const val NO_PHONE = "Wireless debugging is off."
        const val QUESTION = "I found two Danas. Dana Levi or Dana Cohen?"
        val OPTIONS = listOf("Dana Levi", "Dana Cohen")
    }
}

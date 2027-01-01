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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        // Not Android Settings: it hides the windows of other apps.
        runtime.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        overlay = AssistantOverlay(runtime) { cancelled = true }
    }

    @After
    fun tearDown() = overlay.hide()

    @Test
    fun aSpokenAnswerReturnsToTheTask() = runBlocking<Unit> {
        val talk = conversation { it.partial("dana"); "Dana Levi" }
        assertEquals("Dana Levi", talk.ask(QUESTION, OPTIONS))
        assertEquals(listOf(WakeState.ASKING, WakeState.RUNNING), states)
    }

    @Test
    fun anAnswerCanBeTappedWhileTapListens() = runBlocking<Unit> {
        val listening = CompletableDeferred<Unit>()
        val talk = conversation { listening.complete(Unit); awaitCancellation() }
        val answer = async(Dispatchers.Default) { talk.ask(QUESTION, OPTIONS) }
        listening.await()
        awaitNode("Dana Cohen")
        capture("asking")
        touch("Dana Cohen")
        assertEquals("Dana Cohen", withTimeout(5_000) { answer.await() })
    }

    @Test
    fun theWorkingBubbleTakesNoTouches() = runBlocking<Unit> {
        overlay.asking(QUESTION, OPTIONS) {}
        awaitNode(QUESTION)
        overlay.working("Opening Messages")
        capture("working")
        // The driver refuses taps under any window listed here, so the bubble must not be.
        assertNull(ownWindow())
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

    private fun conversation(heard: suspend (Hearing) -> String?) = Conversation(
        runtime, overlay, object : SpeechInput { override suspend fun hear(hearing: Hearing) = heard(hearing) },
        phoneReady = { true }, update = { states += it },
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

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()

    private companion object {
        const val QUESTION = "I found two Danas. Dana Levi or Dana Cohen?"
        val OPTIONS = listOf("Dana Levi", "Dana Cohen")
    }
}

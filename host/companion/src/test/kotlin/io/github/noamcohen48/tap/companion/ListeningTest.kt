package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.voice.Phrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class ListeningTest {
    @Test
    fun goodbyeEndsTheConversationAndOrdinarySentencesDoNot() {
        for (said in listOf("Bye Tap", "bye, tap.", "Goodbye Tap", "good bye", "okay thanks bye tab", "Buy tap", "by", "Bye bye!",
            "bite up", "Pie tap", "by top", "bye Ted", "byy t'p", "bay tab")) {
            assertTrue(said, Phrases.isGoodbye(said))
        }
        for (said in listOf("say bye to Dana", "tap the button", "buy milk", "by tomorrow", "update", "open the app", "tap it", "back", "type it", "step back", "bye to all of them", "goodbye Dana")) {
            assertFalse(said, Phrases.isGoodbye(said))
        }
    }

    @Test
    fun stopMeansTheWorkOnlyWhenItIsAllThatWasSaid() {
        for (said in listOf("Stop", "stop it", "Cancel that.", "never mind", "Hey Tap, stop", "wait, stop")) assertTrue(said, Phrases.isStop(said))
        for (said in listOf("stop the music", "cancel my alarm", "wait")) assertFalse(said, Phrases.isStop(said))
    }

    @Test
    fun silenceStaysAwayFromTheRecognizerAndSpeechKeepsItsStart() {
        val gate = SilenceGate()
        repeat(100) { gate.pass(hum(30)) }
        assertEquals(0, (1..100).sumOf { gate.pass(hum(30)).size })
        // The chunk with speech brings the five before it.
        assertEquals(6, gate.pass(voice(900)).size)
        // The pause after the phrase goes along, then it closes again.
        val after = (1..60).count { gate.pass(hum(30)).isNotEmpty() }
        assertTrue("$after", after in 15..25)
    }

    @Test
    fun aNoisyRoomIsLearnedAndSpeechStillGetsThrough() {
        val gate = SilenceGate()
        repeat(20) { gate.pass(hum(30)) }
        repeat(600) { gate.pass(hum(500)) }
        assertEquals(0, (1..50).sumOf { gate.pass(hum(500)).size })
        assertTrue(gate.pass(voice(2_500)).isNotEmpty())
    }

    private val random = Random(1)
    private fun hum(level: Int) = ShortArray(1_600) { random.nextInt(-level, level + 1).toShort() }
    private fun voice(level: Int) = ShortArray(1_600) { (level * sin(2 * PI * 180 * it / 16_000)).toInt().toShort() }
}

package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.computer.ComputerOffer
import io.github.noamcohen48.tap.companion.model.replacement
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ComputerOfferTest {
    @Test
    fun modelsAreUnderTheProgramThatRunsThem() {
        val offer = ComputerOffer(JSONObject("""{"models":["codex/big","claude/sonnet"],
            "details":{"claude/sonnet":{"name":"Sonnet 5.6","description":"Efficient"}},"unavailable":{"Gemini":"It is off."}}"""))
        assertEquals(
            listOf(ChatModel("codex/big", "big", "", "Codex"), ChatModel("claude/sonnet", "Sonnet 5.6", "Efficient", "Claude")),
            offer.models.map { ComputerOffer.model(it, offer.about) },
        )
        assertEquals(mapOf("Gemini" to "It is off."), ComputerOffer.missing(offer.about))
    }

    @Test
    fun aComputerThatOnlyNamesItsModelsWorks() {
        val offer = ComputerOffer(JSONObject("""{"models":["codex/big"]}"""))
        assertEquals(ChatModel("codex/big", "big", "", "Codex"), ComputerOffer.model("codex/big", offer.about))
        assertEquals(emptyMap<String, String>(), ComputerOffer.missing(JSONObject()))
    }

    @Test
    fun aModelThatIsGoneIsReplacedByOneOfTheSameProgram() {
        val models = listOf("codex/big", "claude/sonnet", "claude/opus")
        assertEquals("claude/opus", replacement("claude/opus", models))
        assertEquals("claude/sonnet", replacement("claude/claude-sonnet-5-5", models))
        assertEquals("codex/big", replacement("gone", models))
        assertEquals("gone", replacement("gone", emptyList()))
    }
}

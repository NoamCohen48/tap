package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.chatgpt.ChatGptModels
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptModelsTest {
    private val sol = ChatModel("gpt-6.2-sol", "GPT-6.2 Sol")
    private val small = ChatModel("small", "Small")

    @Test
    fun listsPickerModelsInTheServersOrder() {
        val models = ChatGptModels.parse(JSONObject("""{"models":[
            {"slug":"small","display_name":"Small","description":"Quick","visibility":"list"},
            {"slug":"internal","display_name":"Internal","visibility":"hide"},
            {"slug":"plain","description":null,"visibility":"list"}]}"""))
        assertEquals(listOf(ChatModel("small", "Small", "Quick"), ChatModel("plain", "plain")), models)
    }

    @Test
    fun aChosenModelThePlanNoLongerOffersFallsBack() {
        assertEquals(small, ChatGptModels.choose(listOf(sol, small), "small"))
        assertEquals(sol, ChatGptModels.choose(listOf(small, sol), "gone"))
        assertEquals(small, ChatGptModels.choose(listOf(small), "gone"))
        assertEquals(ChatGptModels.DEFAULT, ChatGptModels.choose(emptyList(), "small"))
    }
}

package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The "Remove from history" token on a History row's menu, in the shapes YouTube Music sends. */
class HistoryFeedbackTokenTest {

    private fun row(items: String): JsonObject = Json.parseToJsonElement(
        """{ "menu": { "menuRenderer": { "items": [ $items ] } } }""",
    ).jsonObject

    private val notInterested = """
        { "menuServiceItemRenderer": {
          "icon": { "iconType": "NOT_INTERESTED" },
          "serviceEndpoint": { "feedbackEndpoint": { "feedbackToken": "dont-recommend" } }
        } }"""

    private val likeToggle = """
        { "toggleMenuServiceItemRenderer": {
          "defaultIcon": { "iconType": "REMOVE_FROM_HISTORY" },
          "defaultServiceEndpoint": { "feedbackEndpoint": { "feedbackToken": "toggle" } }
        } }"""

    @Test
    fun `today's history icon, with the endpoint nested deeper`() {
        val token = InnertubeParser.extractFeedbackToken(
            row(
                """$notInterested,
                { "menuServiceItemRenderer": {
                  "icon": { "iconType": "REMOVE_FROM_HISTORY" },
                  "serviceEndpoint": { "commandExecutorCommand": { "commands": [
                    { "feedbackEndpoint": { "feedbackToken": "remove-me" } }
                  ] } }
                } }""",
            ),
        )
        assertEquals("remove-me", token)
    }

    @Test
    fun `the older DELETE icon still counts`() {
        val token = InnertubeParser.extractFeedbackToken(
            row(
                """{ "menuServiceItemRenderer": {
                  "icon": { "iconType": "DELETE" },
                  "serviceEndpoint": { "feedbackEndpoint": { "feedbackToken": "old-shape" } }
                } }""",
            ),
        )
        assertEquals("old-shape", token)
    }

    @Test
    fun `another feedback action's token is never taken`() {
        assertNull(InnertubeParser.extractFeedbackToken(row("$notInterested, $likeToggle")))
    }

    @Test
    fun `a row without a menu has none`() {
        assertNull(InnertubeParser.extractFeedbackToken(Json.parseToJsonElement("{}").jsonObject))
    }
}

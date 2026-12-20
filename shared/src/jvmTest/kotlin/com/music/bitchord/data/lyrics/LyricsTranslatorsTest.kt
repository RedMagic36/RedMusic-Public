package com.music.bitchord.data.lyrics

import com.music.bitchord.data.lyrics.LyricsTranslation.Provider
import com.music.bitchord.data.lyrics.LyricsTranslation.Translator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The parts of the API-key translators that decide things without a network. */
class LyricsTranslatorsTest {

    @Test fun batchesKeepTheOrderAndCutAtEitherLimit() {
        val texts = listOf("aaaa", "bb", "cccccc", "d", "ee")
        assertEquals(
            listOf(listOf("aaaa", "bb"), listOf("cccccc"), listOf("d", "ee")),
            Translators.batches(texts, maxTexts = 10, maxChars = 6),
        )
        assertEquals(
            listOf(listOf("aaaa", "bb"), listOf("cccccc", "d"), listOf("ee")),
            Translators.batches(texts, maxTexts = 2, maxChars = 100),
        )
        // A line longer than the limit still goes, on its own.
        assertEquals(
            listOf(listOf("a"), listOf("much too long"), listOf("b")),
            Translators.batches(listOf("a", "much too long", "b"), maxTexts = 10, maxChars = 5),
        )
        assertEquals(emptyList<List<String>>(), Translators.batches(emptyList(), maxTexts = 10, maxChars = 10))
    }

    @Test fun deeplIsToldTheVarietyOrScriptItNeeds() {
        mapOf(
            "en" to "EN-US",
            "en-US" to "EN-US",
            "en-GB" to "EN-GB",
            "en_AU" to "EN-GB",
            "pt" to "PT-BR",
            "pt-BR" to "PT-BR",
            "pt-PT" to "PT-PT",
            "zh" to "ZH-HANS",
            "zh-CN" to "ZH-HANS",
            "zh-TW" to "ZH-HANT",
            "zh_HK" to "ZH-HANT",
            "zh-Hant" to "ZH-HANT",
            "he" to "HE",
            "iw" to "HE",
            "id" to "ID",
            "in" to "ID",
            "no" to "NB",
            "nb" to "NB",
            "ja" to "JA",
            " es-419 " to "ES",
        ).forEach { (tag, expected) -> assertEquals(expected, Translators.deeplTarget(tag), tag) }
    }

    @Test fun theModelIsToldTheLanguageByName() {
        assertEquals("Spanish (es)", Translators.languageName("es"))
        assertEquals("Portuguese (Brazil) (pt-BR)", Translators.languageName("pt-BR"))
        assertEquals("Simplified Chinese (zh-CN)", Translators.languageName("zh-CN"))
        assertEquals("Traditional Chinese (zh-TW)", Translators.languageName("zh-TW"))
        assertEquals("Traditional Chinese (zh-Hant)", Translators.languageName("zh-Hant"))

        val prompt = Translators.systemPrompt("ja", 12)
        assertTrue("Japanese (ja)" in prompt, prompt)
        assertTrue("exactly 12 strings" in prompt, prompt)
    }

    @Test fun theAnswerIsFoundInsideACodeFenceOrASentence() {
        val answer = Translators.parseLines(
            "Here you go:\n```json\n{\"source\": \"es\", \"lines\": [\"Hello\", \"  World  \"]}\n```\nEnjoy!",
            listOf("Hola", "Mundo"),
        )
        assertEquals(listOf("Hello", "World"), answer.texts)
        assertEquals("es", answer.sourceLanguage)
        assertEquals("", Translators.parseLines("""{"lines": ["Hi"]}""", listOf("Hola")).sourceLanguage)
    }

    @Test fun aLineThatCameBackEmptyKeepsItsOriginal() {
        val answer = Translators.parseLines(
            """{"source": "en", "lines": ["Uno", "", "  ", null, 3]}""",
            listOf("One", "Two", "Three", "Four", "Five"),
        )
        assertEquals(listOf("Uno", "Two", "Three", "Four", "Five"), answer.texts)
    }

    @Test fun anAnswerOutOfStepWithTheLyricsIsRefused() {
        val input = listOf("One", "Two")
        listOf(
            """{"source": "es", "lines": ["Uno"]}""",
            """{"source": "es", "lines": ["Uno", "Dos", "Tres"]}""",
            """{"source": "es"}""",
            """{"lines": "Uno Dos"}""",
            "{not json}",
            "Uno\nDos",
            """{"lines": [""",
            "} {",
        ).forEach { text ->
            assertFailsWith<Translators.Failure>(text) { Translators.parseLines(text, input) }
        }
    }

    @Test fun openAiReasoningModelsAreAskedForLittleEffort() {
        listOf("gpt-5", "gpt-5-mini", "GPT-5.1", "o3", "o4-mini").forEach {
            assertTrue(Translators.openAiReasons(it), it)
        }
        listOf("gpt-4o", "gpt-4.1-mini", "gpt-5-chat-latest", "chatgpt-4o-latest", "omni-moderation-latest").forEach {
            assertFalse(Translators.openAiReasons(it), it)
        }
    }

    @Test fun claudeIsAskedOnlyForWhatTheModelTakes() {
        // The default: low effort, the lines schema, and the server-side fallback.
        listOf("claude-opus-5-5", "Claude-Opus-5-5", "claude-sonnet-5-5").forEach {
            assertTrue(Translators.claudeTakesEffort(it), it)
            assertTrue(Translators.claudeTakesSchema(it), it)
            assertTrue(Translators.claudeFallsBack(it), it)
        }
        // Haiku 5.5 has no server-side fallback.
        assertTrue(Translators.claudeTakesEffort("claude-haiku-5-5"))
        assertTrue(Translators.claudeTakesSchema("claude-haiku-5-5"))
        assertFalse(Translators.claudeFallsBack("claude-haiku-5-5"))
        // Haiku 4.5 takes the schema but rejects effort.
        listOf("claude-haiku-4-5", "claude-haiku-4-5-20251001").forEach {
            assertFalse(Translators.claudeTakesEffort(it), it)
            assertTrue(Translators.claudeTakesSchema(it), it)
            assertFalse(Translators.claudeFallsBack(it), it)
        }
        assertFalse(Translators.claudeTakesEffort("claude-opus-4-1-20250805"))
        assertTrue(Translators.claudeTakesSchema("claude-opus-4-1-20250805"))
        listOf("claude-3-5-sonnet-20241022", "claude-3-haiku-20240307", "gpt-5").forEach {
            assertFalse(Translators.claudeTakesEffort(it), it)
            assertFalse(Translators.claudeTakesSchema(it), it)
            assertFalse(Translators.claudeFallsBack(it), it)
        }
    }

    @Test fun aFailedRequestSaysWhyInTheServicesOwnWords() {
        assertEquals(
            "HTTP 401: invalid x-api-key",
            Translators.httpFailure(401, """{"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}}"""),
        )
        assertEquals("HTTP 403: Wrong key", Translators.httpFailure(403, """{"message": " Wrong key "}"""))
        assertEquals("HTTP 401: The key was refused", Translators.httpFailure(401, ""))
        assertEquals("HTTP 404: No such model", Translators.httpFailure(404, "<html>"))
        assertEquals("HTTP 429: Too many requests, or no credit left", Translators.httpFailure(429, """{"error": {}}"""))
        assertEquals("HTTP 456: This month's quota is used up", Translators.httpFailure(456, ""))
        assertEquals("HTTP 503: The service is having trouble", Translators.httpFailure(503, """{"error": {"message": ""}}"""))
        assertEquals("HTTP 418", Translators.httpFailure(418, ""))
        val long = Translators.httpFailure(400, """{"message": "${"x".repeat(500)}"}""")
        assertEquals("HTTP 400: ".length + 200, long.length)
    }

    @Test fun aProviderWithoutItsKeyFallsBackToGoogle() {
        assertEquals(Translator.GOOGLE, Translator(Provider.CLAUDE).effective())
        assertEquals(Translator.GOOGLE, Translator(Provider.DEEPL, apiKey = "  ").effective())
        assertEquals(Translator.GOOGLE, Translator.GOOGLE.effective())
        val claude = Translator(Provider.CLAUDE, apiKey = "key")
        assertEquals(claude, claude.effective())
    }

    @Test fun aBlankModelMeansTheProvidersDefault() {
        assertEquals("claude-opus-5-5", Translator(Provider.CLAUDE, "key").resolvedModel)
        assertEquals("claude-haiku-5-5", Translator(Provider.CLAUDE, "key", " claude-haiku-5-5 ").resolvedModel)
        assertEquals("gpt-5-mini", Translator(Provider.OPENAI, "key", "  ").resolvedModel)
        assertEquals("", Translator(Provider.DEEPL, "key").resolvedModel)
        assertFalse(Provider.DEEPL.hasModel)
        assertTrue(Provider.GEMINI.hasModel)
    }

    @Test fun theKeyIsLeftOutOfLogs() {
        val shown = Translator(Provider.OPENAI, apiKey = "sk-test-not-a-key", model = "gpt-5").toString()
        assertFalse("sk-test-not-a-key" in shown, shown)
    }
}

package app.tellev.core.model

import app.tellev.feature.chat.withRegeneratedSwipe
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MessageReasoningTest {
    private fun message(text: String) = ChatMessage("m", MessageRole.Character, "C", text, 1L)

    @Test fun `legacy timestamp-only swipe info keeps imported active reasoning`() {
        val imported = message("first").copy(
            swipes = listOf("first", "second"),
            metadata = buildJsonObject { put("reasoning", "imported") },
            raw = buildJsonObject { put("swipe_id", 0) },
            swipeInfo = listOf(buildJsonObject { put("send_date", "date") }),
        )
        assertEquals("imported", imported.reasoningParts().reasoning)
        val switched = imported.selectReasoningSwipe(1)
        assertEquals("", switched.reasoningParts().reasoning)
        assertEquals("imported", switched.selectReasoningSwipe(0).reasoningParts().reasoning)
        assertEquals("date", (switched.swipeInfo[0] as JsonObject)["send_date"]!!.jsonPrimitive.content)
    }

    @Test fun `default diagnostics omit response content`() {
        val saved = message("body").withGenerationReasoning(
            MessageReasoning.Parts("body", "thought"), "body", "thought", "stop", false,
        )
        assertFalse(saved.generationDiagnostics()!!.containsKey("response"))
        assertTrue(saved.generationDiagnostics(includeResponse = true)!!.containsKey("response"))
    }

    @Test fun `only a complete same-name leading block is parsed`() {
        assertEquals(MessageReasoning.Parts("body", "thought", "parsed"), MessageReasoning.split(" \n<ThInK>thought</THINK>\nbody"))
        listOf(
            "<think>unclosed body", "<think>thought</reasoning>body",
            "<reasoning><think>nested</think>body</reasoning>",
            "body <think>example</think>", "```html\n<think>example</think>\n```",
            "<html><body><think>example</think></body></html>",
        ).forEach { original ->
            val result = MessageReasoning.split(original)
            assertEquals(original, result.body)
            assertEquals("", result.reasoning)
        }
    }

    @Test fun `API reasoning cannot consume body even with delimiter text`() {
        val result = MessageReasoning.fromResponse("body", "example </reasoning><think>unfinished")
        assertEquals("body", result.body)
        assertEquals("example </reasoning><think>unfinished", result.reasoning)
    }

    @Test fun `unclosed response tags keep their text in reasoning until closed`() {
        for (tag in listOf("think", "reasoning")) {
            val partial = " \n<$tag> thought "
            assertEquals(
                MessageReasoning.Parts("", "api\n\nthought", "unclosed"),
                MessageReasoning.fromResponse(partial, "api"),
            )
            assertEquals(
                MessageReasoning.Parts("answer", "api\n\nthought", "parsed"),
                MessageReasoning.fromResponse("$partial</$tag>\nanswer", "api"),
            )
        }
    }

    @Test fun `mismatched response tags preserve ambiguous body`() {
        val text = "<think>thought</reasoning>answer"
        assertEquals(
            MessageReasoning.Parts(text, "api", "ambiguous"),
            MessageReasoning.fromResponse(text, "api"),
        )
    }

    @Test fun `retry and interrupted variants retain their own reasoning including empty slots`() {
        val old = message("<reasoning>old</reasoning>first")
        val second = old.withRegeneratedSwipe("second").withGenerationReasoning(
            MessageReasoning.Parts("second", "new"), "second", "new", "stop", true,
        )
        val third = second.withRegeneratedSwipe("").withGenerationReasoning(
            MessageReasoning.Parts("", "partial"), "", "partial", "interrupted", true,
        )
        val fourth = third.withRegeneratedSwipe("fourth").withGenerationReasoning(
            MessageReasoning.Parts("fourth"), "fourth", "", "stop", true,
        )
        val restored = Json.decodeFromString(ChatMessage.serializer(), Json.encodeToString(ChatMessage.serializer(), fourth))
        assertEquals(listOf("old", "new", "partial", ""), (0..3).map { restored.selectReasoningSwipe(it).reasoningParts().reasoning })
        assertEquals(listOf("first", "second", "", "fourth"), (0..3).map { restored.selectReasoningSwipe(it).reasoningParts().body })
        assertEquals("<reasoning>old</reasoning>first", restored.swipes[0])
        assertEquals("", restored.metadata["reasoning"]?.jsonPrimitive?.content)
    }

    @Test fun `imported Tavern extra is retained when adding first retry`() {
        val old = message("first").copy(metadata = buildJsonObject { put("reasoning", "imported") })
        val next = old.withRegeneratedSwipe("next").withGenerationReasoning(MessageReasoning.Parts("next"), "next", "", "stop", true)
        assertEquals("imported", next.selectReasoningSwipe(0).reasoningParts().reasoning)
        assertEquals("", next.reasoningParts().reasoning)
    }

    @Test fun `reasoning opener behind own-line wrapper tags is parsed`() {
        // Meowssiah's real shape: the whole reply wrapped in <soliumbra_reply>.
        assertEquals(
            MessageReasoning.Parts("body", "thought", "parsed"),
            MessageReasoning.split("<soliumbra_reply>\r\n<think_nya>thought</think_nya>\r\nbody"),
        )
        assertEquals(
            MessageReasoning.Parts("body", "thought", "parsed"),
            MessageReasoning.split("<wrap_a>\n<wrap_b>\n<thinking_v2>thought</thinking_v2>\nbody"),
        )
        // Unclosed behind a wrapper stays ambiguous (all body), matching ST.
        val unclosed = "<soliumbra_reply>\r\n<think_nya>thought and body"
        assertEquals(
            MessageReasoning.Parts(unclosed, "", "ambiguous"),
            MessageReasoning.split(unclosed),
        )
        assertEquals("ambiguous", MessageReasoning.split("<wrap>\n<think_nya>t</think>body").status)
        // Wrapper tags glued on one line are document markup, not a reply wrapper.
        val doc = MessageReasoning.split("<html><body><think>n</think>rest")
        assertEquals("<html><body><think>n</think>rest", doc.body)
        assertEquals("none", doc.status)
    }

    @Test fun `editing the body to close a wrapper-hidden block re-splits`() {
        val edited = message("<soliumbra_reply>\n<think_nya>thought and body")
        assertEquals("<soliumbra_reply>\n<think_nya>thought and body", edited.reasoningParts().body)
        assertEquals("", edited.reasoningParts().reasoning)
        assertEquals("ambiguous", edited.reasoningParts().status)
        val closed = edited.copy(content = "<soliumbra_reply>\n<think_nya>thought</think_nya>\nbody")
        val parts = closed.reasoningParts()
        assertEquals("body", parts.body)
        assertEquals("thought", parts.reasoning)
        assertEquals("parsed", parts.status)
    }

    @Test fun `preset-specific reasoning tag suffixes are parsed`() {
        assertEquals(MessageReasoning.Parts("body", "thought", "parsed"), MessageReasoning.split("<think_nya>thought</think_nya>\nbody"))
        assertEquals(MessageReasoning.Parts("body", "thought", "parsed"), MessageReasoning.split(" \n<Thinking_v2>thought</THINKING_V2>\nbody"))
        assertEquals(
            MessageReasoning.Parts("", "api\n\nthought", "unclosed"),
            MessageReasoning.fromResponse(" \n<think_nya> thought ", "api"),
        )
        assertEquals(
            MessageReasoning.Parts("answer", "api\n\nthought", "parsed"),
            MessageReasoning.fromResponse(" \n<think_nya> thought </think_nya>\nanswer", "api"),
        )
        // A differing suffix on the closing tag stays ambiguous, like mismatched base names.
        assertEquals("ambiguous", MessageReasoning.split("<think_nya>thought</think>body").status)
    }

    @Test fun `inline tag block wins over a stale stored record`() {
        val edited = message("<think_nya>real</think_nya>\nbody").copy(
            metadata = buildJsonObject {
                put("reasoning", "old record")
                put("tellev_reasoning_separated", true)
            },
        )
        val parts = edited.reasoningParts()
        assertEquals("body", parts.body)
        assertEquals("real\n\nold record", parts.reasoning)
        assertEquals("parsed", parts.status)
        // Without an inline block the stored record is still used as-is.
        assertEquals("old record", edited.copy(content = "plain body").reasoningParts().reasoning)
    }

    @Test fun `user tags are never removed`() {
        val user = message("<think>literal</think>question").copy(role = MessageRole.User)
        assertEquals(user.content, user.reasoningParts().body)
    }
}

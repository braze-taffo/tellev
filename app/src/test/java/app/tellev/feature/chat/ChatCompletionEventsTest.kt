package app.tellev.feature.chat

import app.tellev.core.extension.*
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.*
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.OpenAiCompatibleAdapter
import app.tellev.core.provider.ProviderConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class ChatCompletionEventsTest {
    private val prompt = PromptBuildResult(listOf(
        PromptMessage(MessageRole.System, content = "system", channel = "main"),
        PromptMessage(MessageRole.Character, name = "Alice", content = "story\n<StatusPlaceHolderImpl/>", channel = "chat"),
        PromptMessage(MessageRole.Tool, content = "tool result"),
    ), listOf("stop"), 256, "fixture", PromptDiagnostics(listOf("world")))

    @Test fun `unchanged events preserve original prompt and role metadata`() = runBlocking {
        val names = mutableListOf<String>()
        val result = ChatCompletionEvents.prepare(host { event ->
            names += event.name
            val data = event.payload.getValue("args").jsonArray.first().jsonObject
            val key = when(event.name) { StEventCatalog.CHAT_COMPLETION_PROMPT_READY -> "chat"; StEventCatalog.GENERATE_AFTER_DATA -> "prompt"; else -> "messages" }
            assertEquals(listOf("system", "assistant", "tool"), data.getValue(key).jsonArray.map { it.jsonObject.getValue("role").jsonPrimitive.content })
            event.payload
        }, prompt)
        assertSame(prompt, result)
        assertEquals(listOf(StEventCatalog.CHAT_COMPLETION_PROMPT_READY, StEventCatalog.GENERATE_AFTER_DATA, StEventCatalog.CHAT_COMPLETION_SETTINGS_READY), names)
    }

    @Test fun `script-injected EJS is rendered after the settings stage and completion settings follow`() = runBlocking {
        // The build pass already persisted its own writes; the finalizer stands in
        // for DefaultPromptTemplateProcessor.renderAfterScripts.
        val built = prompt.copy(
            promptTemplateVariableUpdates = PromptTemplateVariableUpdates(local = buildJsonObject { put("first", 1) }),
            templateFinalizer = PromptTemplateFinalizer { messages ->
                PromptTemplateResult(messages.map { message ->
                    if (!message.content.contains("<%")) message else message.copy(content = message.content.replace("<%= 7*6 %>", "42"))
                }, variableUpdates = PromptTemplateVariableUpdates(local = buildJsonObject { put("injected", 1) }))
            },
        )
        val adapter = OpenAiCompatibleAdapter()
        val result = ChatCompletionEvents.prepare(host { event ->
            if (event.name != StEventCatalog.CHAT_COMPLETION_PROMPT_READY) event.payload else {
                val data = event.payload.getValue("args").jsonArray.first().jsonObject
                val chat = JsonArray(data.getValue("chat").jsonArray + buildJsonObject { put("role", "system"); put("content", "probe <%= 7*6 %>") })
                buildJsonObject { put("args", JsonArray(listOf(JsonObject(data + ("chat" to chat))))) }
            }
        }, ProviderConfig("openai-compatible", "https://fixture.invalid/v1", model = "fixture"),
            GenerateRequest(built, GenerationPreset("p", "p", "openai-compatible")), adapter).request
        assertTrue(result.prompt.messages.any { it.content == "probe 42" })
        assertTrue(result.prompt.messages.none { it.content.contains("<%") })
        assertEquals(buildJsonObject { put("injected", 1) }, result.prompt.promptTemplateVariableUpdates.local)
        // Completion-settings adapters send the settings JSON verbatim: it must carry the rendered messages too.
        val wire = result.completionSettings!!.getValue("messages").jsonArray.map { it.jsonObject.getValue("content").jsonPrimitive.content }
        assertTrue(wire.toString(), wire.any { it == "probe 42" })
        assertTrue(wire.toString(), wire.none { it.contains("<%") })
    }

    @Test fun `the tail reminder is the last line, after scripts folded the chat`() = runBlocking {
        val adapter = OpenAiCompatibleAdapter()
        val config = ProviderConfig("openai-compatible", "https://fixture.invalid/v1", model = "fixture")
        // A squashing preset's script: the main prompt and the newest floor stay, the floors
        // before them become one message.
        val folding = host { event ->
            if (event.name != StEventCatalog.CHAT_COMPLETION_PROMPT_READY) event.payload else {
                val data = event.payload.getValue("args").jsonArray.first().jsonObject
                val chat = data.getValue("chat").jsonArray
                val folded = chat.drop(1).dropLast(1).joinToString("\n") { it.jsonObject.getValue("content").jsonPrimitive.content }
                buildJsonObject { put("args", JsonArray(listOf(JsonObject(data + ("chat" to JsonArray(listOf(
                    chat.first(),
                    buildJsonObject { put("role", "assistant"); put("content", "folded $folded") },
                    chat.last(),
                ))))))) }
            }
        }
        suspend fun send(built: PromptBuildResult) = ChatCompletionEvents.prepare(folding, config,
            GenerateRequest(built, GenerationPreset("p", "p", "openai-compatible")), adapter).request

        val tailed = send(prompt.copy(tailPrompt = "【时间标签】"))
        // No script saw it; it still ends the request.
        assertEquals(4, tailed.prompt.messages.size)
        assertEquals("folded story\n<StatusPlaceHolderImpl/>", tailed.prompt.messages[1].content)
        assertEquals(MessageRole.System, tailed.prompt.messages.last().role)
        assertEquals("【时间标签】", tailed.prompt.messages.last().content)
        // Completion-settings adapters send the settings JSON: it carries the tail too.
        assertEquals("【时间标签】", tailed.completionSettings!!.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content)
        // Ahead of a prefill, which the model goes on writing.
        val prefill = send(prompt.copy(
            messages = prompt.messages + PromptMessage(MessageRole.Assistant, content = "prefill"),
            tailPrompt = "【时间标签】",
        )).prompt.messages
        assertEquals("prefill", prefill.last().content)
        assertEquals("【时间标签】", prefill.dropLast(1).last().content)
        // Without one nothing is added.
        assertEquals(3, send(prompt).prompt.messages.size)
    }

    @Test fun `the tail context rides in its own message ahead of the time tag`() = runBlocking {
        val adapter = OpenAiCompatibleAdapter()
        val config = ProviderConfig("openai-compatible", "https://fixture.invalid/v1", model = "fixture")
        suspend fun send(built: PromptBuildResult) = ChatCompletionEvents.prepare(host { event -> event.payload }, config,
            GenerateRequest(built, GenerationPreset("p", "p", "openai-compatible")), adapter).request

        // 顺序：微信内容块（context）在前、时间标签（tail）收尾，都是脚本之后才插入的 System。
        val both = send(prompt.copy(tailContextPrompt = "【微信内容】", tailPrompt = "【时间标签】")).prompt.messages
        assertEquals(5, both.size)
        assertEquals("【微信内容】", both[3].content)
        assertEquals(MessageRole.System, both[3].role)
        assertEquals("【时间标签】", both.last().content)
        // 只有 context：它自己收尾。
        val contextOnly = send(prompt.copy(tailContextPrompt = "【微信内容】")).prompt.messages
        assertEquals(4, contextOnly.size)
        assertEquals("【微信内容】", contextOnly.last().content)
        // prefill 情形：两条都插在它前面。
        val prefill = send(prompt.copy(
            messages = prompt.messages + PromptMessage(MessageRole.Assistant, content = "prefill"),
            tailContextPrompt = "【微信内容】",
            tailPrompt = "【时间标签】",
        )).prompt.messages
        assertEquals(listOf("【微信内容】", "【时间标签】", "prefill"), prefill.drop(3).map { it.content })
        // 都没有：原样。
        assertEquals(3, send(prompt).prompt.messages.size)
    }

    @Test fun `invalid listener output stops the request instead of silently discarding script edits`() = runBlocking {
        for (invalid in listOf(JsonNull, JsonPrimitive("bad"), JsonArray(listOf(buildJsonObject {
            put("role", "unknown"); put("content", "wrong")
        })), JsonArray(listOf(buildJsonObject { put("role", "assistant"); put("content", 42) })))) {
            try { ChatCompletionEvents.prepare(host { event ->
                val key = when(event.name) { StEventCatalog.CHAT_COMPLETION_PROMPT_READY -> "chat"; StEventCatalog.GENERATE_AFTER_DATA -> "prompt"; else -> "messages" }
                buildJsonObject { put("args", JsonArray(listOf(buildJsonObject { put(key, invalid) }))) }
            }, prompt); fail("Invalid listener result was accepted") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun `request filters change outgoing text while preserving prompt settings and source`() = runBlocking {
        val result = ChatCompletionEvents.prepare(host { event ->
            if (event.name != StEventCatalog.CHAT_COMPLETION_SETTINGS_READY) event.payload else {
                val data = event.payload.getValue("args").jsonArray.first().jsonObject
                val messages = data.getValue("messages").jsonArray.map { element ->
                    val message = element.jsonObject
                    JsonObject(message + ("content" to JsonPrimitive(message.getValue("content").jsonPrimitive.content.replace("\n<StatusPlaceHolderImpl/>", ""))))
                }
                buildJsonObject { put("args", JsonArray(listOf(JsonObject(data + ("messages" to JsonArray(messages)))))) }
            }
        }, prompt)
        assertEquals("story", result.messages[1].content)
        assertEquals(MessageRole.Character, result.messages[1].role)
        assertEquals("chat", result.messages[1].channel)
        assertEquals("story\n<StatusPlaceHolderImpl/>", prompt.messages[1].content)
        assertEquals(MessageRole.Tool, result.messages[2].role)
        assertEquals(prompt.stop, result.stop)
        assertEquals(prompt.maxTokens, result.maxTokens)
        assertSame(prompt.diagnostics, result.diagnostics)
    }

    private fun host(transform: (ExtensionEvent) -> JsonObject): ExtensionHost =
        Proxy.newProxyInstance(ExtensionHost::class.java.classLoader, arrayOf(ExtensionHost::class.java)) { _, method, args ->
            check(method.name == "emitMutable")
            transform(args[0] as ExtensionEvent)
        } as ExtensionHost
}

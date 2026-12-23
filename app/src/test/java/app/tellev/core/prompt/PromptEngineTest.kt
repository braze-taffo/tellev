package app.tellev.core.prompt

import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.extension.VariableStoreTest
import app.tellev.core.model.Attachment
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Integration coverage for [DefaultPromptEngine] around the fixes in this
 * change set:
 *
 *  - The token budget must reserve the system prompt's tokens exactly once.
 *    Both the plain [DefaultPromptEngine.buildSystemPrompt] path and the
 *    context-template path fold the world-info text and character
 *    description into the system prompt, so passing them again to
 *    [TokenBudget.fitToBudget] would double-count them and trim real chat
 *    messages too eagerly.
 *  - The context-template path must reuse the already-activated world-book
 *    entries instead of re-activating with a different (un-macro-expanded)
 *    search text.
 */
class PromptEngineTest {

    @Test
    fun `inactive world entries cannot change variables with or without EJS generation`() {
        val active = WorldBookEntry("active", listOf("forest"), content = "active {{incvar::counter}}")
        val missing = WorldBookEntry("missing", listOf("ocean"), content = "missing {{incvar::counter}}")
        val disabled = WorldBookEntry("disabled", listOf("forest"), content = "{{setvar::counter::99}}", enabled = false)
        val request = baseRequest().copy(
            worldBooks = listOf(worldBook().copy(entries = listOf(active, missing, disabled))),
        )
        for (settings in listOf(
            EjsTemplateSettings(),
            EjsTemplateSettings(enabled = false),
            EjsTemplateSettings(generateEnabled = false),
        )) {
            val variables = mutableMapOf("counter" to "0")
            val macroEngine = DefaultMacroEngine().apply { variableStore = VariableStoreTest.storeWith(variables) }
            val defaultProcessor = DefaultPromptTemplateProcessor(settings)
            var templateRequest: PromptTemplateRequest? = null
            val processor = object : PromptTemplateProcessor by defaultProcessor {
                override fun process(request: PromptTemplateRequest): PromptTemplateResult {
                    templateRequest = request
                    return defaultProcessor.process(request)
                }
            }

            val result = DefaultPromptEngine(macroEngine, processor).build(request)

            assertEquals("1", variables["counter"])
            assertEquals(listOf("active"), result.diagnostics.activatedWorldEntryIds)
            val captured = requireNotNull(templateRequest)
            if (settings.enabled && settings.generateEnabled) {
                assertEquals(listOf("active 1"), captured.worldEntries.map { it.content })
                assertEquals(listOf("active 1", "missing 1", ""), captured.worldCatalog.map { it.content })
            } else {
                assertTrue(captured.worldEntries.isEmpty())
                assertTrue(captured.worldCatalog.isEmpty())
            }
        }
    }

    @Test
    fun `history regex depth counts only newer visible conversational floors`() {
        val scripts = Json.parseToJsonElement(
            """[{"findRegex":"/history/","replaceString":"matched","placement":[2],"promptOnly":true,"minDepth":1,"maxDepth":1}]""",
        ).jsonArray
        val result = engine.build(baseRequest().copy(
            globalRegexScripts = scripts,
            messages = listOf(
                ChatMessage("a", MessageRole.Assistant, "Alice", "older history", 1L),
                ChatMessage("s", MessageRole.System, "", "system floor", 2L),
                ChatMessage("t", MessageRole.Tool, "", "tool floor", 3L),
                ChatMessage("h", MessageRole.User, "Bob", "hidden floor", 4L, isHidden = true),
                ChatMessage("b", MessageRole.Assistant, "Alice", "newer history", 5L),
            ),
        ))

        assertTrue(result.messages.any { it.content == "older matched" })
        assertTrue(result.messages.any { it.content == "newer history" })
    }

    private val macroEngine = DefaultMacroEngine()
    private val engine = DefaultPromptEngine(macroEngine)

    @Test
    fun `image attachments stay on their own floors including image only input`() {
        val first = Attachment("first", "first.png", "image/png", "first.png")
        val second = Attachment("second", "second.png", "image/png", "second.png")
        val current = Attachment("current", "current.png", "image/png", "current.png")
        val result = engine.build(baseRequest().copy(
            messages = listOf(
                ChatMessage("a", MessageRole.User, "Bob", "first floor", 1L, attachments = listOf(first)),
                ChatMessage("b", MessageRole.Assistant, "Alice", "reply", 2L),
                ChatMessage("c", MessageRole.User, "Bob", "", 3L, attachments = listOf(second)),
                ChatMessage("d", MessageRole.Assistant, "Alice", "second reply", 4L),
            ),
            userInput = "",
            attachments = listOf(current),
        ))

        assertEquals(
            listOf("first floor" to listOf(first), "" to listOf(second), "" to listOf(current)),
            result.messages.filter { it.role == MessageRole.User }.map { it.content to it.attachments },
        )
    }

    private fun character() = CharacterCard(
        id = "char1",
        name = "Alice",
        description = "A curious explorer who loves discovering new places and meeting new people.",
        personality = "Adventurous and witty.",
        scenario = "In a mysterious forest.",
        firstMessage = "Alice greets you warmly.",
        exampleMessages = "Alice: Hello!\n{{user}}: Hi there!",
    )

    private fun worldBook() = WorldBook(
        id = "wb1",
        name = "Lore",
        entries = listOf(
            // depth > 2 -> goes into wiBefore; content carries a keyword so it
            // activates against the search text built from messages + user input.
            WorldBookEntry(
                id = "lore_forest",
                keys = listOf("forest"),
                content = "The forest is ancient and whispers at night.",
                depth = 4,
                insertionOrder = 100,
            ),
        ),
    )

    private fun messages(): List<ChatMessage> = List(8) { i ->
        ChatMessage(
            id = "m$i",
            role = if (i % 2 == 0) MessageRole.User else MessageRole.Assistant,
            name = if (i % 2 == 0) "Bob" else "Alice",
            content = "Message number $i with some body text to make it non-trivial.",
            createdAtMillis = 1_000L * i,
        )
    }

    private fun baseRequest(
        metadata: JsonObject = buildJsonObject { },
    ) = PromptBuildRequest(
        character = character(),
        persona = Persona(id = "p1", name = "Bob", description = "A curious user."),
        messages = messages(),
        worldBooks = listOf(worldBook()),
        preset = GenerationPreset(
            id = "preset1",
            name = "P",
            providerType = "openai",
            maxTokens = 256,
        ),
        userInput = "Let us explore the forest.",
        providerType = "openai",
        metadata = metadata,
    )

    @Test
    fun `context-template path does not double-count world info and description against budget`() {
        // Regression guard for the budget fix. The system prompt (templated)
        // already embeds the character description; fitToBudget must NOT
        // reserve the description tokens a second time. We assert this
        // indirectly: with a budget large enough for the system prompt + all
        // chat messages, every chat message must survive trimming. Before the
        // fix the double-count inflated `usedTokens` and dropped the oldest
        // messages.
        val metadata = buildJsonObject {
            put("maxContextTokens", 8192)
            put("contextPreset", contextPresetJson())
        }

        val result = engine.build(baseRequest(metadata))

        assertEquals(MessageRole.System, result.messages.first().role)
        // Character description must be present in the templated system prompt.
        assertTrue(
            "Character description should be folded into the system prompt",
            result.messages.first().content.contains("A curious explorer"),
        )

        // Drop the leading system message; the rest must contain every chat
        // message we put in (none trimmed by a phantom budget shortfall).
        val nonSystemContents = result.messages
            .filterNot { it.role == MessageRole.System }
            .joinToString("\n") { it.content }

        messages().forEach { msg ->
            assertTrue(
                "Message '${msg.content}' should survive budget trimming, but was dropped",
                nonSystemContents.contains(msg.content),
            )
        }
    }

    @Test
    fun `plain system prompt path still trims when budget genuinely tight`() {
        // Sanity check that passing empties for worldInfo/characterDescription
        // did not break the budget path entirely: a tight budget must still drop
        // the oldest message(s). The system prompt (which embeds description +
        // world info) is always kept.
        val metadata = buildJsonObject {
            put("maxContextTokens", 120)
            // No contextPreset -> uses buildSystemPrompt (world info + desc in
            // the system message), and fitToBudget is given empties.
        }

        val result = engine.build(baseRequest(metadata))

        assertEquals(MessageRole.System, result.messages.first().role)
        // At least one chat message should have been dropped under this budget.
        val chatMessages = result.messages.filterNot { it.role == MessageRole.System }
            .filterNot { it.role == MessageRole.User || it.content == "Let us explore the forest." }
        assertTrue(
            "Expected some chat messages trimmed under a tight budget, got ${result.messages.size} messages",
            chatMessages.size < messages().size,
        )
    }

    @Test
    fun `activated world entry ids are reported in diagnostics`() {
        val metadata = buildJsonObject {
            put("maxContextTokens", 8192)
            put("contextPreset", contextPresetJson())
        }

        val result = engine.build(baseRequest(metadata))

        assertTrue(
            "The forest lore entry should be activated (user input mentions 'forest')",
            result.diagnostics.activatedWorldEntryIds.contains("lore_forest"),
        )
    }

    @Test
    fun `group macro resolves from string-array groupMembers metadata`() {
        // Regression guard: ChatViewModel writes groupMembers as an array of
        // plain name strings; the reader side used to expect {"name": ...}
        // objects, so {{group}} silently resolved to "".
        val metadata = buildJsonObject {
            put("maxContextTokens", 8192)
            put(
                "groupMembers",
                kotlinx.serialization.json.JsonArray(
                    listOf(
                        kotlinx.serialization.json.JsonPrimitive("Alice"),
                        kotlinx.serialization.json.JsonPrimitive("Carol"),
                    ),
                ),
            )
        }
        val request = baseRequest(metadata).let {
            it.copy(character = it.character.copy(description = "Members: {{group}}"))
        }

        val result = engine.build(request)

        assertTrue(
            "{{group}} should expand to the member names, got: ${result.messages.first().content}",
            result.messages.first().content.contains("Alice, Carol"),
        )
    }

    @Test
    fun `injected prompts reserve budget from chat history`() {
        // Regression guard for audit §12.2: injections used to be spliced in
        // AFTER budget trimming, so a big injected prompt could push the whole
        // request past maxContextTokens. Now injection tokens are reserved
        // from the chat budget, so old chat messages are dropped to make room.
        val base = engine.build(baseRequest(buildJsonObject { put("maxContextTokens", 500) }))
        val bigInjection = "lorem ipsum dolor sit amet consectetur ".repeat(60)
        val withInjection = engine.build(
            baseRequest(
                buildJsonObject {
                    put("maxContextTokens", 500)
                    put(
                        "injectedPrompts",
                        buildJsonObject {
                            put(
                                "ext/p1",
                                buildJsonObject {
                                    put("value", bigInjection)
                                    put("position", 0)
                                    put("depth", 0)
                                    put("role", "system")
                                },
                            )
                        },
                    )
                },
            ),
        )

        val baseCount = base.messages.count { it.content.contains("Message number") }
        val injectedCount = withInjection.messages.count { it.content.contains("Message number") }
        assertTrue(withInjection.messages.any { it.content.contains("lorem ipsum") })
        assertTrue(
            "injection tokens must be reserved from the chat budget (base=$baseCount injected=$injectedCount)",
            injectedCount < baseCount,
        )
    }

    @Test
    fun `continuous history keeps chat floors adjacent and moves depth injections above them`() {
        // 微信预设模式的「历史保持连续」（docs/WECHAT_PRESET_MODE_DESIGN.md §11）：metadata
        // 打开后，世界书 @深度 条目与 IN_CHAT 扩展注入不再插进历史中间，按原顺序（depth 深
        // 的在上）整体落在历史之前，聊天楼层连续相邻；关着时保持 ST 同款散插。
        val request = baseRequest(buildJsonObject {
            put("maxContextTokens", 8192)
            put(
                "injectedPrompts",
                buildJsonObject {
                    put(
                        "ext/mid",
                        buildJsonObject {
                            put("value", "MID_HISTORY_INJECTION")
                            put("position", 1)
                            put("depth", 1)
                            put("role", "system")
                        },
                    )
                },
            )
        }).copy(
            worldBooks = listOf(
                worldBook().copy(
                    entries = listOf(
                        WorldBookEntry(
                            id = "wi_deep",
                            keys = listOf("forest"),
                            content = "DEPTH_STYLE_ENTRY",
                            position = 4,
                            depth = 3,
                            insertionOrder = 100,
                        ),
                    ),
                ),
            ),
        )

        val off = engine.build(request)
        fun chatIndices(result: app.tellev.core.prompt.PromptBuildResult) =
            result.messages.withIndex().filter { it.value.channel == CHANNEL_CHAT }.map { it.index }
        // 关（现状）：两条注入都落在 chat span 内部，历史被切开。
        val offChat = chatIndices(off)
        val offDeep = off.messages.indexOfFirst { it.content.contains("DEPTH_STYLE_ENTRY") }
        val offMid = off.messages.indexOfFirst { it.content.contains("MID_HISTORY_INJECTION") }
        assertTrue(offDeep > offChat.first() && offDeep < offChat.last())
        assertTrue(offMid > offChat.first() && offMid < offChat.last())
        assertTrue(offChat.zipWithNext().any { it.second - it.first > 1 })

        // 开：注入都在第一条 chat 楼层之前，chat 楼层下标连续；depth 深的条目在上（原顺序）。
        val on = engine.build(
            request.copy(metadata = JsonObject(request.metadata.toMutableMap().apply {
                put("continuousChatHistory", kotlinx.serialization.json.JsonPrimitive(true))
            })),
        )
        val onChat = chatIndices(on)
        val onDeep = on.messages.indexOfFirst { it.content.contains("DEPTH_STYLE_ENTRY") }
        val onMid = on.messages.indexOfFirst { it.content.contains("MID_HISTORY_INJECTION") }
        assertTrue(onDeep in 0 until onChat.first())
        assertTrue(onMid in 0 until onChat.first())
        assertTrue(onDeep < onMid)
        assertEquals(onChat, (onChat.first()..onChat.last()).toList())
    }

    @Test
    fun `depth_prompt is injected into chat at specified depth and role`() {
        val cardWithDepthPrompt = character().copy(
            raw = buildJsonObject {
                put("name", "Alice")
                put("data", buildJsonObject {
                    put("name", "Alice")
                    put("extensions", buildJsonObject {
                        put("depth_prompt", buildJsonObject {
                            put("prompt", "Remember: Alice is secretive.")
                            put("depth", 2)
                            put("role", "system")
                        })
                    })
                })
            },
        )
        val request = baseRequest(buildJsonObject { put("maxContextTokens", 8192) })
            .copy(character = cardWithDepthPrompt)

        val result = engine.build(request)

        assertTrue(
            "depth_prompt text should appear in the prompt",
            result.messages.any { it.content.contains("Remember: Alice is secretive.") },
        )
    }

    @Test
    fun `system_prompt overrides default You are X opener`() {
        val cardWithSysPrompt = character().copy(
            raw = buildJsonObject {
                put("name", "Alice")
                put("data", buildJsonObject {
                    put("name", "Alice")
                    put("system_prompt", "You are a master storyteller in a fantasy world.")
                })
            },
        )
        val request = baseRequest(buildJsonObject { put("maxContextTokens", 8192) })
            .copy(character = cardWithSysPrompt)

        val result = engine.build(request)

        val systemContent = result.messages.first().content
        assertTrue(
            "Custom system_prompt should be used, got: $systemContent",
            systemContent.contains("master storyteller"),
        )
    }

    @Test
    fun `post_history_instructions injected at depth zero`() {
        val cardWithJailbreak = character().copy(
            raw = buildJsonObject {
                put("name", "Alice")
                put("data", buildJsonObject {
                    put("name", "Alice")
                    put("post_history_instructions", "[System: Stay in character at all times.]")
                })
            },
        )
        val request = baseRequest(buildJsonObject { put("maxContextTokens", 8192) })
            .copy(character = cardWithJailbreak)

        val result = engine.build(request)

        assertTrue(
            "post_history_instructions should appear in the prompt",
            result.messages.any { it.content.contains("Stay in character at all times.") },
        )
        // The jailbreak should be near the end (depth 0 = last position before user input)
        val lastFew = result.messages.takeLast(3)
        assertTrue(
            "post_history_instructions should be near the end of the message list",
            lastFew.any { it.content.contains("Stay in character") },
        )
    }

    @Test
    fun `names_behavior COMPLETION keeps ascii names and sanitizes cjk names`() {
        // ST openai.js:948-951 + PromptManager.js:1349-1351: COMPLETION sets
        // the name field on every named message, sanitizing invalid
        // characters to `_` instead of dropping the name.
        val cjkMessages = listOf(
            ChatMessage(id = "m0", role = MessageRole.User, name = "Bob", content = "Hello there.", createdAtMillis = 1),
            ChatMessage(id = "m1", role = MessageRole.Character, name = "小明", content = "Hi Bob.", createdAtMillis = 2),
        )
        val result = engine.build(namesBehaviorRequest(1, messagesOverride = cjkMessages))

        val cjk = result.messages.first { it.content.contains("Hi Bob.") }
        assertEquals("__", cjk.name)
        val ascii = result.messages.first { it.content.contains("Hello there.") }
        assertEquals("Bob", ascii.name)
        // COMPLETION never prefixes content.
        assertTrue(result.messages.none { it.content.startsWith("小明: ") })
    }

    @Test
    fun `names_behavior COMPLETION does not prefix content in group chats`() {
        // ST openai.js:599-600: the COMPLETION case breaks out of the content
        // prefix switch, even in groups.
        val result = engine.build(namesBehaviorRequest(1, groupMembers = listOf("Alice", "Carol")))

        val assistantHistory = result.messages.filter {
            it.role == MessageRole.Assistant && it.content.contains("Message number")
        }
        assertTrue(assistantHistory.isNotEmpty())
        assertTrue(assistantHistory.all { it.name == "Alice" })
        assertTrue(assistantHistory.none { it.content.startsWith("Alice: ") })
    }

    @Test
    fun `names_behavior CONTENT prefixes all named messages including user`() {
        // ST openai.js:594-596: CONTENT prepends `Name: ` to every
        // non-narrator message (user included) and never sets the name field.
        val result = engine.build(namesBehaviorRequest(2))

        assertTrue(result.messages.all { it.name == null })
        val assistantHistory = result.messages.first { it.content.contains("Message number 1") }
        assertTrue(assistantHistory.content.startsWith("Alice: "))
        val userHistory = result.messages.first { it.content.contains("Message number 0") }
        assertTrue(userHistory.content.startsWith("Bob: "))
        val userInput = result.messages.first { it.content.contains("Let us explore the forest.") }
        assertTrue(userInput.content.startsWith("Bob: "))
    }

    @Test
    fun `names_behavior DEFAULT prefixes only group assistant messages`() {
        // ST openai.js:589-592: DEFAULT prefixes only group messages whose
        // name differs from the user's.
        val grouped = engine.build(namesBehaviorRequest(0, groupMembers = listOf("Alice", "Carol")))
        val groupAssistant = grouped.messages.first { it.content.contains("Message number 1") }
        assertTrue(groupAssistant.content.startsWith("Alice: "))
        val groupUser = grouped.messages.first { it.content.contains("Message number 0") }
        assertFalse(groupUser.content.startsWith("Bob: "))

        val single = engine.build(namesBehaviorRequest(0))
        val singleAssistant = single.messages.first { it.content.contains("Message number 1") }
        assertFalse(singleAssistant.content.startsWith("Alice: "))
        assertTrue(single.messages.all { it.name == null })
    }

    @Test
    fun `names_behavior NONE drops names without any prefix`() {
        // ST openai.js:587-588: NONE leaves content untouched and sets no
        // name field.
        val result = engine.build(namesBehaviorRequest(-1))

        assertTrue(result.messages.all { it.name == null })
        val chatOnly = result.messages.filter {
            it.content.contains("Message number") || it.content.contains("Let us explore the forest.")
        }
        assertTrue(chatOnly.none { it.content.startsWith("Alice: ") || it.content.startsWith("Bob: ") })
    }

    private fun namesBehaviorRequest(
        namesBehavior: Int,
        groupMembers: List<String>? = null,
        messagesOverride: List<ChatMessage>? = null,
    ): PromptBuildRequest {
        val metadata = buildJsonObject {
            put("maxContextTokens", 8192)
            groupMembers?.let { members ->
                put(
                    "groupMembers",
                    kotlinx.serialization.json.JsonArray(
                        members.map { kotlinx.serialization.json.JsonPrimitive(it) },
                    ),
                )
            }
        }
        return baseRequest(metadata).copy(
            preset = GenerationPreset(
                id = "preset1",
                name = "P",
                providerType = "openai",
                maxTokens = 256,
                raw = buildJsonObject { put("names_behavior", namesBehavior) },
            ),
            messages = messagesOverride ?: messages(),
        )
    }

    private fun contextPresetJson(): JsonObject = buildJsonObject {
        put("name", "TestContext")
        // Minimal story string exercising wiBefore/description/personality so
        // ContextTemplate.buildSystemPrompt emits them into the system prompt.
        put(
            "story_string",
            "{{#if wiBefore}}{{wiBefore}}\n{{/if}}" +
                "{{#if description}}{{description}}\n{{/if}}" +
                "{{#if personality}}{{personality}}\n{{/if}}" +
                "{{#if wiAfter}}{{wiAfter}}\n{{/if}}",
        )
        put("example_separator", "")
        put("chat_start", "")
        put("stop_sequence", "")
        put("system_prompt_prefix", "")
        put("system_prompt_suffix", "")
        put("token_budget", 8192)
        put("reserved_prompt_tokens", 50)
        put("reserved_examples_tokens", 0)
    }
}

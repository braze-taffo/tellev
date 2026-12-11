package app.tellev.core.prompt

import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.model.MessageRole
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PromptTemplateProcessorTest {

    @Test
    fun `process renders for-of loops`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "<% for (const item of ['red', 'blue']) { %><%= item %> <% } %>",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )

        assertEquals("red blue ", result.messages.single().content)
    }

    @Test
    fun `renderAfterScripts renders EJS injected by scripts on top of the build pass`() {
        val processor = DefaultPromptTemplateProcessor()
        val request = PromptTemplateRequest(
            messages = listOf(PromptMessage(MessageRole.System, content = "already rendered")),
            context = MacroContext(),
            metadata = buildJsonObject { put("promptTemplateVariables", buildJsonObject { put("name", "tellev") }) },
        )
        // What the build pass wrote (e.g. setvar in the system prompt) must be visible to scripts' templates.
        val prior = PromptTemplateVariableUpdates(local = buildJsonObject { put("stage", "标准母子距离") })
        val injected = listOf(
            PromptMessage(MessageRole.System, content = "already rendered"),
            PromptMessage(MessageRole.System, content = "stage: <%= getvar('stage') %> / <%= getvar('name') + '!'%>"),
        )
        val result = processor.renderAfterScripts(injected, request, prior)
        assertEquals("already rendered", result.messages[0].content)
        assertEquals("stage: 标准母子距离 / tellev!", result.messages[1].content)
        assertEquals(PromptTemplateVariableUpdates(), result.variableUpdates)
        // Nothing left to render: the list comes back as is, so callers can stay identity-based.
        val only = injected.take(1)
        val untouched = processor.renderAfterScripts(only, request, prior)
        assertTrue(untouched.messages === only)
        assertEquals(PromptTemplateVariableUpdates(), untouched.variableUpdates)
    }

    @Test
    fun `renderAfterScripts is skipped when rendering is off`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(enabled = true, generateEnabled = true, renderEnabled = false),
        )
        val injected = listOf(PromptMessage(MessageRole.System, content = "<%= getvar('x') %>"))
        val result = processor.renderAfterScripts(injected, PromptTemplateRequest(injected, MacroContext(), buildJsonObject { }), PromptTemplateVariableUpdates())
        assertTrue(result.messages === injected)
    }

    @Test
    fun `renderMessage evaluates a floor's own EJS once and reports its writes`() {
        val processor = DefaultPromptTemplateProcessor()
        val request = PromptTemplateRequest(
            messages = emptyList(),
            context = MacroContext(),
            metadata = buildJsonObject { put("promptTemplateLocalVariables", buildJsonObject { put("stage", "身体记忆") }) },
        )
        val floor = PromptTemplateMessageContext(messageId = 3, isLast = true, isUser = true)
        val result = processor.renderMessage("stage=<%= getvar('stage') %>|<% setLocalVar('stage', '主动越界') %>", request, floor)
        assertEquals("stage=身体记忆|", result.content)
        assertEquals(buildJsonObject { put("stage", "主动越界") }, result.variableUpdates.local)
        // Text without a template comes back untouched; raw evaluation off disables the pass.
        assertEquals("plain", processor.renderMessage("plain", request, floor).content)
        val off = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(enabled = true, generateEnabled = true, renderEnabled = true, rawMessageEvaluationEnabled = false),
        )
        assertEquals("<%= getvar('stage') %>", off.renderMessage("<%= getvar('stage') %>", request, floor).content)
    }

    @Test
    fun `process reports unsupported helper calls`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "Before <% activateRegex(/x/g, '') %> after",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )

        assertEquals("Before  after", result.messages.single().content)
        assertTrue(result.warnings.any { it.contains("activateRegex") })
    }

    @Test
    fun `process applies generate regex before matched message`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = "System"),
                    PromptMessage(role = MessageRole.User, content = "Ask about academy."),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
                worldEntries = listOf(
                    PromptTemplateWorldEntry(
                        id = "regex",
                        content = "[GENERATE:REGEX:academy:BEFORE]\nRegex note.",
                    ),
                ),
            ),
        )

        assertEquals("Regex note.\nAsk about academy.", result.messages[1].content)
    }

    @Test
    fun `process uses comment directive with entry content as body`() {
        val processor = DefaultPromptTemplateProcessor()
        val entry = PromptTemplateWorldEntry(
            id = "comment-inject",
            content = "Comment body.",
            raw = buildJsonObject {
                put("comment", JsonPrimitive("@INJECT pos=1 role=system"))
            },
        )

        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = "System"),
                    PromptMessage(role = MessageRole.User, content = "User"),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
                worldEntries = listOf(entry),
            ),
        )

        assertEquals("", processor.systemPromptContentFor(entry))
        assertEquals("Comment body.", result.messages[1].content)
        assertEquals(MessageRole.System, result.messages[1].role)
    }

    @Test
    fun `process keeps local and global variables in separate scopes`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "<%= getvar('shared') %>|<%= getglobalvar('shared') %>|<%= variables.shared %>",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject {
                    put("promptTemplateLocalVariables", buildJsonObject {
                        put("shared", "local")
                    })
                    put("promptTemplateGlobalVariables", buildJsonObject {
                        put("shared", "global")
                    })
                },
            ),
        )

        assertEquals("local|global|local", result.messages.single().content)
        assertNull(result.variableUpdates.local)
        assertNull(result.variableUpdates.global)
    }

    @Test
    fun `process reports scoped setvar updates for persistence`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "<% setvar('mood', 'calm') %><% setglobalvar('chapter', 'two') %>",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject {
                    put("promptTemplateLocalVariables", buildJsonObject {
                        put("mood", "tense")
                    })
                    put("promptTemplateGlobalVariables", buildJsonObject {
                        put("chapter", "one")
                    })
                },
            ),
        )

        assertEquals("", result.messages.single().content)
        // ST default scope: bare setvar writes the message layer (variables.ts:307).
        assertNull(result.variableUpdates.local)
        assertEquals("calm", result.variableUpdates.message?.get("mood")?.jsonPrimitive?.content)
        assertEquals("two", result.variableUpdates.global?.get("chapter")?.jsonPrimitive?.content)
    }

    @Test
    fun `process supports ST camelCase variable functions`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "<% setGlobalVar('chapter', 'two') %><% setLocalVar('mood', 'calm') %>" +
                            "<%= getGlobalVar('chapter') %>|<%= getLocalVar('mood') %>|" +
                            "<%= incGlobalVar('count', 5) %>|<%= decLocalVar('lives', 2) %>",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject {
                    put("promptTemplateLocalVariables", buildJsonObject {
                        put("mood", "tense")
                        put("lives", 3)
                    })
                    put("promptTemplateGlobalVariables", buildJsonObject {
                        put("chapter", "one")
                        put("count", 10)
                    })
                },
            ),
        )

        assertEquals("two|calm|15|1", result.messages.single().content)
        assertEquals("two", result.variableUpdates.global?.get("chapter")?.jsonPrimitive?.content)
        assertEquals("calm", result.variableUpdates.local?.get("mood")?.jsonPrimitive?.content)
    }

    @Test
    fun `process supports delvar and insert variable functions`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "<% delLocalVar('gone') %>" +
                            "<% insertLocalVar('list', 'b') %><% insertLocalVar('list', 'a', 0) %>" +
                            "<%= getLocalVar('list.0') %><%= getLocalVar('list.1') %>|<%= getLocalVar('gone', {defaults: 'deleted'}) %>|" +
                            "<% insertGlobalVar('scalar', 'v') %><%= getGlobalVar('scalar') %>",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject {
                    put("promptTemplateLocalVariables", buildJsonObject {
                        put("gone", "x")
                        put("list", kotlinx.serialization.json.buildJsonArray { })
                    })
                },
            ),
        )

        // list: insert 'b' (push) then 'a' at index 0 -> [a, b]; 'gone' deleted -> fallback.
        assertEquals("ab|deleted|v", result.messages.single().content)
    }

    @Test
    fun `legacy merged variables remain local for getvar compatibility`() {
        val processor = DefaultPromptTemplateProcessor()
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(PromptMessage(MessageRole.System, content = "<%= getvar('mode') %>")),
                context = MacroContext(),
                metadata = buildJsonObject {
                    put("promptTemplateVariables", buildJsonObject { put("mode", "story") })
                },
            ),
        )

        assertEquals("story", result.messages.single().content)
    }

    // ── Settings-controlled behavior ──────────────────────────────────

    @Test
    fun `process skips all template processing when disabled`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(enabled = false),
        )
        val template = "<% for (const item of ['red', 'blue']) { %><%= item %> <% } %>"
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = template),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )
        // Template should be returned unchanged
        assertEquals(template, result.messages.single().content)
    }

    @Test
    fun `process skips generate instruction blocks when generateLoaderEnabled is false`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(generateLoaderEnabled = false),
        )
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = "System"),
                    PromptMessage(role = MessageRole.User, content = "Ask about academy."),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
                worldEntries = listOf(
                    PromptTemplateWorldEntry(
                        id = "regex",
                        content = "[GENERATE:REGEX:academy:BEFORE]\nRegex note.",
                    ),
                ),
            ),
        )
        // The GENERATE instruction should NOT be applied; the user message
        // should remain unchanged.
        assertEquals("Ask about academy.", result.messages[1].content)
    }

    @Test
    fun `generateEnabled false skips instructions and EJS rendering`() {
        val processor = DefaultPromptTemplateProcessor(EjsTemplateSettings(generateEnabled = false))
        val messages = listOf(
            PromptMessage(role = MessageRole.System, content = "<%= 'rendered' %>"),
            PromptMessage(role = MessageRole.User, content = "Ask about academy."),
        )
        val request = PromptTemplateRequest(
            messages = messages,
            context = MacroContext(),
            metadata = buildJsonObject { },
            worldEntries = listOf(
                PromptTemplateWorldEntry(id = "regex", content = "[GENERATE:REGEX:academy:BEFORE]\nRegex note."),
            ),
        )

        assertEquals(PromptTemplateResult(messages = messages), processor.process(request))
    }

    @Test
    fun `process skips EJS rendering when renderEnabled is false`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(renderEnabled = false),
        )
        val template = "<%= 'hello' %>"
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = template),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )
        // EJS should NOT be rendered; the template should be returned as-is
        assertEquals(template, result.messages.single().content)
    }

    @Test
    fun `process applies instruction blocks even when renderEnabled is false`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(renderEnabled = false),
        )
        val result = processor.process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(role = MessageRole.System, content = "System"),
                    PromptMessage(role = MessageRole.User, content = "Ask about academy."),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
                worldEntries = listOf(
                    PromptTemplateWorldEntry(
                        id = "regex",
                        content = "[GENERATE:REGEX:academy:BEFORE]\nRegex note.",
                    ),
                ),
            ),
        )
        // Instruction blocks should still be applied (generate phase)
        assertEquals("Regex note.\nAsk about academy.", result.messages[1].content)
    }

    @Test
    fun `ejsSettings can be updated at runtime`() {
        val processor = DefaultPromptTemplateProcessor()
        // Initially enabled - template should render
        val template = "<%= 'hello' %>"
        val result1 = processor.process(
            PromptTemplateRequest(
                messages = listOf(PromptMessage(role = MessageRole.System, content = template)),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )
        assertEquals("hello", result1.messages.single().content)

        // Disable rendering
        processor.ejsSettings = EjsTemplateSettings(renderEnabled = false)
        val result2 = processor.process(
            PromptTemplateRequest(
                messages = listOf(PromptMessage(role = MessageRole.System, content = template)),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )
        assertEquals(template, result2.messages.single().content)

        // Re-enable rendering
        processor.ejsSettings = EjsTemplateSettings.DEFAULT
        val result3 = processor.process(
            PromptTemplateRequest(
                messages = listOf(PromptMessage(role = MessageRole.System, content = template)),
                context = MacroContext(),
                metadata = buildJsonObject { },
            ),
        )
        assertEquals("hello", result3.messages.single().content)
    }

    @Test
    fun `systemPromptContentFor returns raw content when disabled`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(enabled = false),
        )
        val entry = PromptTemplateWorldEntry(
            id = "test",
            content = "Normal text.\n[GENERATE:BEFORE]\nInstruction body.",
        )
        // When disabled, the raw content should be returned unchanged
        assertEquals("Normal text.\n[GENERATE:BEFORE]\nInstruction body.", processor.systemPromptContentFor(entry))
    }

    @Test
    fun `systemPromptContentFor strips instructions when generateLoaderEnabled`() {
        val processor = DefaultPromptTemplateProcessor(
            ejsSettings = EjsTemplateSettings(enabled = true, generateLoaderEnabled = true),
        )
        val entry = PromptTemplateWorldEntry(
            id = "test",
            content = "Normal text.\n[GENERATE:BEFORE]\nInstruction body.",
        )
        // When enabled, the instruction marker and its body are stripped,
        // leaving only the normal text portion.
        assertEquals("Normal text.", processor.systemPromptContentFor(entry))
    }
    @Test
    fun `getwi resolves current character book recursively with EJS trim markers`() {
        val result = DefaultPromptTemplateProcessor().process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "before\n<%- await getwi(null, '仙界介绍') -%>\nafter",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
                currentWorldBookId = "character-card",
                worldCatalog = listOf(
                    PromptTemplateWorldEntry(
                        id = "1",
                        bookId = "character-card",
                        bookName = "道渊",
                        comment = "仙界介绍",
                        content = "仙界：<%- await getwi(null, '仙界核心区域') -%>",
                    ),
                    PromptTemplateWorldEntry(
                        id = "2",
                        bookId = "character-card",
                        comment = "仙界核心区域",
                        content = "核心区域已载入",
                    ),
                ),
            ),
        )

        assertEquals("before\n仙界：核心区域已载入after", result.messages.single().content)
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `getwi returns empty and warns for missing and cyclic entries`() {
        val result = DefaultPromptTemplateProcessor().process(
            PromptTemplateRequest(
                messages = listOf(
                    PromptMessage(
                        role = MessageRole.System,
                        content = "<%- await getwi(null, 'missing') -%>|<%- await getwi(null, 'loop-a') -%>",
                    ),
                ),
                context = MacroContext(),
                metadata = buildJsonObject { },
                currentWorldBookId = "character-card",
                worldCatalog = listOf(
                    PromptTemplateWorldEntry(
                        id = "a",
                        bookId = "character-card",
                        comment = "loop-a",
                        content = "<%- await getwi(null, 'loop-b') -%>",
                    ),
                    PromptTemplateWorldEntry(
                        id = "b",
                        bookId = "character-card",
                        comment = "loop-b",
                        content = "<%- await getwi(null, 'loop-a') -%>",
                    ),
                ),
            ),
        )

        assertEquals("|", result.messages.single().content)
        assertTrue(result.warnings.any { it.contains("entry not found") })
        assertTrue(result.warnings.any { it.contains("recursion stopped") })
    }

}

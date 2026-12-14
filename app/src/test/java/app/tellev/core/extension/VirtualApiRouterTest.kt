package app.tellev.core.extension

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.WorldBook
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.PresetCategory
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

class VirtualApiRouterTest {

    @Test fun `compact worldbook resolution reads fresh content and preserves unknown data`() = runBlocking {
        val raw = json.parseToJsonElement("""{"unknown":{"keep":true},"entries":{"17":{"uid":17,"content":"before","custom":42}}}""").jsonObject
        store.saveWorldBook(WorldBook("target", "中文书名", app.tellev.core.storage.codec.WorldBookCodec.parseWorldBookEntries(raw), raw))
        store.saveWorldBook(WorldBook("other", "其他", emptyList(), json.parseToJsonElement("""{"unrelated":"${"x".repeat(100000)}"}""").jsonObject))
        suspend fun read(name: String) = router.route(VirtualApiRequest("POST", "/api/tellev/worldbook", body = """{"name":"$name"}"""))
        val first = read("中文书名")
        assertEquals(200, first.status)
        assertTrue(first.body.length < 10000)
        assertTrue(!first.body.contains("unrelated"))
        val book = json.decodeFromString(WorldBook.serializer(), first.body)
        assertEquals("before", book.entries.single().content)
        assertEquals("42", book.entries.single().raw["custom"]!!.jsonPrimitive.content)
        store.saveWorldBook(book.copy(name = "已改名", entries = book.entries.map { it.copy(content = "after") }))
        assertEquals(404, read("中文书名").status)
        val updated = json.decodeFromString(WorldBook.serializer(), read("已改名").body)
        assertEquals("after", updated.entries.single().content)
        assertEquals("true", updated.raw["unknown"]!!.jsonObject["keep"]!!.jsonPrimitive.content)
        assertEquals(200, read("target").status)
        store.deleteWorldBook("target")
        assertEquals(404, read("target").status)
        assertEquals(ExtensionPermission.Storage, requiredExtensionPermissionForPath("/api/tellev/worldbook"))
    }

    @Test fun `worldbook index observes raw edits and duplicate names retain listing precedence`() = runBlocking {
        store.saveWorldBook(WorldBook("first", "相同名称", emptyList()))
        store.saveWorldBook(WorldBook("second", "相同名称", emptyList()))
        val expected = store.listWorldBooks().first { it.name == "相同名称" }.id
        suspend fun read(name: String) = router.route(VirtualApiRequest("POST", "/api/tellev/worldbook", body = """{"name":"$name"}"""))
        assertEquals(expected, json.parseToJsonElement(read("相同名称").body).jsonObject["id"]!!.jsonPrimitive.content)
        // Raw ST edits bypass saveWorldBook; the file signature must invalidate the cached name.
        val path = layout.worlds.resolve("$expected.json")
        Files.write(path, """{"name":"raw-edited-name","entries":{}}""".toByteArray())
        assertEquals(expected, json.parseToJsonElement(read("raw-edited-name").body).jsonObject["id"]!!.jsonPrimitive.content)
        Files.delete(path)
        assertEquals(404, read("raw-edited-name").status)
    }

    private lateinit var tempDir: Path
    private lateinit var layout: StDirectoryLayout
    private lateinit var store: FileStDataStore
    private lateinit var secretStore: InMemorySecretStore
    private lateinit var router: VirtualApiRouter
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("tellev-api-test-")
        layout = StDirectoryLayout.fromRoot(tempDir)
        store = FileStDataStore(layout)
        secretStore = InMemorySecretStore()
        router = VirtualApiRouter(store, ProviderRegistry(emptyList()), secretStore)
        runBlocking { store.bootstrap() }
    }

    @After
    fun tearDown() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `GET _version returns tellev version`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/version"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["version"]?.jsonPrimitive?.content?.contains("tellev") == true)
    }

    @Test
    fun `GET _api_characters returns empty list when no characters`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/characters"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["characters"]?.jsonArray?.isEmpty() == true)
    }

    @Test
    fun `character edit route updates card data fields`() = runBlocking {
        store.saveCharacter(CharacterCard(
            id = "edited_card",
            name = "Edited Card",
            description = "Before",
            systemPrompt = "Old prompt",
        ))

        val response = router.route(VirtualApiRequest(
            "POST",
            "/api/characters/edit",
            body = """{"id":"edited_card","description":"After","system_prompt":"New prompt"}""",
        ))

        assertEquals(200, response.status)
        val restored = store.readCharacter("edited_card")
        assertEquals("After", restored.description)
        assertEquals("New prompt", restored.systemPrompt)
    }

    // ── parseSimpleQuery URL-decoding (guard for the parseSimpleQuery fix) ──
    // Query params must be URL-decoded so %-encoded characters (and '+' as a
    // space) match real names. Before the fix the raw `My%20Char` / `My+Char`
    // was passed straight through and never matched a stored session whose
    // characterId contained a space.

    private suspend fun saveSessionFor(characterId: String) {
        store.saveChatSession(
            ChatSession(
                id = "chat-$characterId",
                title = "Talk",
                characterId = characterId,
                groupId = null,
                messages = listOf(
                    ChatMessage(
                        id = "m1",
                        role = MessageRole.User,
                        name = "Bob",
                        content = "hello",
                        createdAtMillis = 1L,
                    ),
                ),
            ),
        )
    }

    @Test
    fun `list chats decodes percent-encoded space in characterId`() = runBlocking {
        saveSessionFor("My Char")
        val response = router.route(VirtualApiRequest("GET", "/api/chats?characterId=My%20Char"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertEquals(1, body["chats"]?.jsonArray?.size)
    }

    @Test
    fun `list chats decodes plus as space in characterId`() = runBlocking {
        saveSessionFor("My Char")
        val response = router.route(VirtualApiRequest("GET", "/api/chats?characterId=My+Char"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertEquals(1, body["chats"]?.jsonArray?.size)
    }

    @Test
    fun `list chats decodes non-ASCII characters in characterId`() = runBlocking {
        saveSessionFor("角色甲")
        val encoded = java.net.URLEncoder.encode("角色甲", "UTF-8")
        val response = router.route(VirtualApiRequest("GET", "/api/chats?characterId=$encoded"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertEquals(1, body["chats"]?.jsonArray?.size)
    }

    @Test
    fun `list chats returns empty when no session matches decoded characterId`() = runBlocking {
        saveSessionFor("My Char")
        val response = router.route(VirtualApiRequest("GET", "/api/chats?characterId=Other"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertEquals(0, body["chats"]?.jsonArray?.size)
    }

    @Test
    fun `POST _api_settings_get returns world_names and character_names`() = runBlocking {
        val response = router.route(VirtualApiRequest("POST", "/api/settings/get"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["world_names"]?.jsonArray != null)
        assertTrue(body["character_names"]?.jsonArray != null)
    }

    @Test
    fun `GET _api_settings returns presets array`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/settings"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["presets"]?.jsonArray != null)
    }

    @Test
    fun `GET _api_secrets returns secret ids`() = runBlocking {
        secretStore.putSecret("api_key_openai", "sk-test")
        val response = router.route(VirtualApiRequest("GET", "/api/secrets"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["secretIds"]?.jsonArray?.isNotEmpty() == true)
    }

    @Test
    fun `POST _api_secrets writes and GET reads back`() = runBlocking {
        val writeResponse = router.route(
            VirtualApiRequest(
                "POST",
                "/api/secrets",
                body = """{"id":"test_key","value":"secret_value"}""",
            ),
        )
        assertEquals(200, writeResponse.status)

        val readResponse = router.route(VirtualApiRequest("GET", "/api/secrets/test_key"))
        assertEquals(200, readResponse.status)
        val body = json.parseToJsonElement(readResponse.body).jsonObject
        assertEquals("secret_value", body["value"]?.jsonPrimitive?.content)
    }

    @Test
    fun `DELETE _api_secrets removes secret`() = runBlocking {
        secretStore.putSecret("to_delete", "value")
        val deleteResponse = router.route(VirtualApiRequest("DELETE", "/api/secrets/to_delete"))
        assertEquals(200, deleteResponse.status)
        assertEquals(null, secretStore.readSecret("to_delete"))
    }

    @Test
    fun `POST _api_secrets_write uses ST-style key field`() = runBlocking {
        val response = router.route(
            VirtualApiRequest(
                "POST",
                "/api/secrets/write",
                body = """{"key":"my_secret","value":"abc123"}""",
            ),
        )
        assertEquals(200, response.status)
        assertEquals("abc123", secretStore.readSecret("my_secret"))
    }

    @Test
    fun `POST _api_secrets_read uses ST-style key field`() = runBlocking {
        secretStore.putSecret("read_test", "value123")
        val response = router.route(
            VirtualApiRequest(
                "POST",
                "/api/secrets/read",
                body = """{"key":"read_test"}""",
            ),
        )
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertEquals("value123", body["value"]?.jsonPrimitive?.content)
    }

    @Test
    fun `GET _api_providers returns provider list`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/providers"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["providers"]?.jsonArray != null)
    }

    @Test
    fun `GET _api_groups returns empty list`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/groups"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["groups"]?.jsonArray != null)
    }

    @Test
    fun `GET _api_personas returns empty list`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/personas"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["personas"]?.jsonArray != null)
    }

    @Test
    fun `GET _api_worlds returns empty list`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/worlds"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        assertTrue(body["worlds"]?.jsonArray != null)
    }

    @Test
    fun `unknown route returns 404`() = runBlocking {
        val response = router.route(VirtualApiRequest("GET", "/api/nonexistent"))
        assertEquals(404, response.status)
    }

    @Test
    fun `POST _api_backends_chat-completions_generate returns 501`() = runBlocking {
        val response = router.route(
            VirtualApiRequest("POST", "/api/backends/chat-completions/generate", body = "{}"),
        )
        assertEquals(501, response.status)
    }

    @Test
    fun `POST _api_chats_message-field returns 501`() = runBlocking {
        val response = router.route(
            VirtualApiRequest(
                "POST",
                "/api/chats/test-chat/message-field",
                body = """{"index":"0","field":"message","value":"test"}""",
            ),
        )
        assertEquals(501, response.status)
    }

    @Test
    fun `POST _api_extensions_install returns 501`() = runBlocking {
        val response = router.route(
            VirtualApiRequest("POST", "/api/extensions/install", body = "{}"),
        )
        assertEquals(501, response.status)
    }

    @Test
    fun `POST _api_extensions_version reports built-in compatibility shims as partial`() = runBlocking {
        for (extensionName in listOf("ST-Prompt-Template", "酒馆助手")) {
            val response = router.route(
                VirtualApiRequest(
                    "POST",
                    "/api/extensions/version",
                    body = """{"name":"$extensionName"}""",
                ),
            )

            assertEquals(200, response.status)
            val body = json.parseToJsonElement(response.body).jsonObject
            assertEquals("true", body["installed"]?.jsonPrimitive?.content)
            assertEquals("false", body["compatible"]?.jsonPrimitive?.content)
            assertEquals("partial", body["compatibilityLevel"]?.jsonPrimitive?.content)
            assertTrue(body["limitations"]?.jsonArray?.isNotEmpty() == true)
        }
    }

    // ── Preset writes must not destroy prompt lists ─────────────────────
    // Regression tests for the audit finding: presetFromRaw used to ignore
    // prompts/prompts_unused/prompt_order in the request body, and
    // FileStDataStore.savePreset then rewrote merged["prompts"] = [] whenever
    // the raw contained a "prompts" key — silently destroying prompt lists on
    // TavernHelper.setPreset/createPreset/replacePreset/updatePresetWith.

    private val stPresetBody = """
        {
          "category": "openai",
          "name": "promptkeep",
          "preset": {
            "temperature": 0.9,
            "seed": 12345,
            "prompts": [
              {"identifier": "main", "name": "Main Prompt", "role": "system", "content": "You are X."},
              {"identifier": "chatHistory", "marker": true},
              {"identifier": "jailbreak", "name": "JB", "role": "system", "content": "Do Y."}
            ],
            "prompt_order": [
              {"character_id": 100001, "order": [
                {"identifier": "main", "enabled": true},
                {"identifier": "chatHistory", "enabled": true},
                {"identifier": "jailbreak", "enabled": false}
              ]}
            ]
          }
        }
    """.trimIndent()

    @Test
    fun `POST presets_create preserves prompt list`() = runBlocking {
        val response = router.route(VirtualApiRequest("POST", "/api/presets/create", body = stPresetBody))
        assertEquals(201, response.status)

        val saved = requireNotNull(store.readPreset(PresetCategory.OpenAi, "promptkeep"))
        assertEquals(listOf("main", "chatHistory", "jailbreak"), saved.prompts.map { it.identifier })
        assertEquals(false, saved.prompts.first { it.identifier == "jailbreak" }.enabled)
        // On-disk raw must keep a non-empty prompts array (was rewritten to [] before the fix).
        assertEquals(3, saved.raw["prompts"]?.jsonArray?.size)
        assertEquals(12345L, saved.seed)
    }

    @Test
    fun `POST presets_replace applies new prompt list`() = runBlocking {
        router.route(VirtualApiRequest("POST", "/api/presets/create", body = stPresetBody))
        val replaceBody = """
            {"category":"openai","name":"promptkeep","load":false,"preset":{
              "prompts":[{"identifier":"nsp","name":"New","role":"user","content":"fresh"}]
            }}
        """.trimIndent()
        val response = router.route(VirtualApiRequest("POST", "/api/presets/replace", body = replaceBody))
        assertEquals(200, response.status)

        val saved = requireNotNull(store.readPreset(PresetCategory.OpenAi, "promptkeep"))
        assertEquals(listOf("nsp"), saved.prompts.map { it.identifier })
        assertEquals("fresh", saved.prompts[0].content)
        // Scalars not present in the replacement body are inherited from the existing preset.
        assertEquals(12345L, saved.seed)
    }

    @Test
    fun `POST presets_replace without prompts keeps existing prompt list`() = runBlocking {
        router.route(VirtualApiRequest("POST", "/api/presets/create", body = stPresetBody))
        val replaceBody = """{"category":"openai","name":"promptkeep","load":false,"preset":{"temperature":0.5}}"""
        val response = router.route(VirtualApiRequest("POST", "/api/presets/replace", body = replaceBody))
        assertEquals(200, response.status)

        val saved = requireNotNull(store.readPreset(PresetCategory.OpenAi, "promptkeep"))
        assertEquals(listOf("main", "chatHistory", "jailbreak"), saved.prompts.map { it.identifier })
        assertEquals(0.5, saved.temperature ?: -1.0, 0.0001)
    }

    // ── ST-style worldinfo / characters routes ─────────────────────────

    @Test
    fun `POST worldinfo_get returns entries as uid-keyed object`() = runBlocking {
        val stJson = """{"name":"Lore","entries":{"0":{"uid":0,"key":["dragon"],"content":"lore"}}}"""
        java.nio.file.Files.createDirectories(layout.worlds)
        layout.worlds.resolve("lore.json").toFile().writeText(stJson)
        val response = router.route(VirtualApiRequest("POST", "/api/worldinfo/get", body = """{"name":"lore"}"""))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonObject
        val entries = body["entries"]?.jsonObject
        assertTrue(entries != null && entries["0"] != null)
        assertEquals("lore", entries!!["0"]!!.jsonObject["content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `POST worldinfo_list returns bare array`() = runBlocking {
        java.nio.file.Files.createDirectories(layout.worlds)
        layout.worlds.resolve("lore.json").toFile().writeText("""{"name":"Lore","entries":{}}""")
        val response = router.route(VirtualApiRequest("POST", "/api/worldinfo/list", body = "{}"))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonArray
        assertEquals(1, body.size)
        assertEquals("lore", body[0].jsonObject["file_id"]?.jsonPrimitive?.content)
        assertEquals("Lore", body[0].jsonObject["name"]?.jsonPrimitive?.content)
    }

    @Test
    fun `POST worldinfo_edit writes the file verbatim`() = runBlocking {
        val body = """{"name":"edited","data":{"name":"Edited","entries":{"0":{"uid":0,"key":["x"],"content":"new"}}}}"""
        val response = router.route(VirtualApiRequest("POST", "/api/worldinfo/edit", body = body))
        assertEquals(200, response.status)
        val book = store.readWorldBook("edited")
        assertEquals(1, book.entries.size)
        assertEquals("new", book.entries[0].content)
    }

    @Test
    fun `chats get then save round-trips an edit`() = runBlocking {
        // Regression: /chats/get was switched to the ST row shape while /save
        // still only decoded tellev's internal shape, so every row failed to
        // deserialize, was skipped, and the endpoint still answered 200 — a
        // read/modify/write cycle silently wrote nothing.
        saveSessionFor("bob")
        val chatId = "chat-bob"

        val get = router.route(
            VirtualApiRequest("POST", "/api/chats/get", body = """{"file_name":"$chatId"}"""),
        )
        assertEquals(200, get.status)
        val rows = json.parseToJsonElement(get.body).jsonArray
        assertEquals(2, rows.size) // header + one message

        val edited = buildString {
            append("""{"file_name":"$chatId","chat":[""")
            append(rows[0])
            append(",")
            append(rows[1].jsonObject.toMutableMap().let { row ->
                row["mes"] = kotlinx.serialization.json.JsonPrimitive("edited text")
                kotlinx.serialization.json.JsonObject(row)
            })
            append("]}")
        }
        val save = router.route(VirtualApiRequest("POST", "/api/chats/save", body = edited))
        assertEquals(200, save.status)

        val reloaded = store.readChatSession(chatId)
        assertEquals(1, reloaded.messages.size)
        assertEquals("edited text", reloaded.messages[0].content)
        assertEquals(MessageRole.User, reloaded.messages[0].role)
    }

    @Test
    fun `POST characters_all returns bare array`() = runBlocking {
        val response = router.route(VirtualApiRequest("POST", "/api/characters/all", body = "{}"))
        assertEquals(200, response.status)
        // Must parse as a bare JSON array (ST shape), not a wrapper object.
        assertTrue(json.parseToJsonElement(response.body).jsonArray.isEmpty())
    }

    @Test
    fun `chat saves and appends route through the external write port`() = runBlocking {
        // Direct chat writes from scripts must go quiesce → write → notify so they stay
        // out of the coordinator's in-flight tail and the bumped revision is re-adopted.
        val calls = mutableListOf<String>()
        router.externalChatWrites.register(object : ExternalChatWritePort {
            override suspend fun quiesce(sessionId: String) { calls.add("quiesce:$sessionId") }
            override suspend fun notifyWritten(sessionId: String) { calls.add("notify:$sessionId") }
        })
        saveSessionFor("port")
        val chatId = "chat-port"

        val get = router.route(VirtualApiRequest("POST", "/api/chats/get", body = """{"file_name":"$chatId"}"""))
        assertEquals(200, get.status)
        val rows = json.parseToJsonElement(get.body).jsonArray
        val saveBody = buildString {
            append("""{"file_name":"$chatId","chat":[""")
            append(rows[0])
            append(",")
            append(rows[1].jsonObject.toMutableMap().let { row ->
                row["mes"] = kotlinx.serialization.json.JsonPrimitive("edited text")
                kotlinx.serialization.json.JsonObject(row)
            })
            append("]}")
        }
        assertEquals(200, router.route(VirtualApiRequest("POST", "/api/chats/save", body = saveBody)).status)

        val append = router.route(
            VirtualApiRequest(
                "POST", "/api/chats/$chatId/messages",
                body = """{"id":"m-append","role":"user","name":"Bob","content":"appended","createdAtMillis":3}""",
            ),
        )
        assertEquals(200, append.status)

        assertEquals(listOf("quiesce:$chatId", "notify:$chatId", "quiesce:$chatId", "notify:$chatId"), calls)
        val reloaded = store.readChatSession(chatId)
        assertEquals("edited text", reloaded.messages[0].content)
        assertEquals("appended", reloaded.messages[1].content)
    }

    @Test
    fun `POST chats_get returns ST-shaped bare array with metadata header`() = runBlocking {
        store.saveChatSession(
            ChatSession(
                id = "chat-1",
                title = "T",
                characterId = "char1",
                groupId = null,
                messages = listOf(
                    ChatMessage(
                        id = "m1",
                        role = MessageRole.User,
                        name = "Bob",
                        content = "hello",
                        createdAtMillis = 1L,
                    ),
                    ChatMessage(
                        id = "m2",
                        role = MessageRole.Assistant,
                        name = "Alice",
                        content = "hi there",
                        createdAtMillis = 2L,
                    ),
                ),
            ),
        )
        val response = router.route(VirtualApiRequest("POST", "/api/chats/get", body = """{"file_name":"chat-1"}"""))
        assertEquals(200, response.status)
        val body = json.parseToJsonElement(response.body).jsonArray
        // First element is the metadata header, then messages with ST field names.
        assertTrue(body[0].jsonObject["chat_metadata"] != null)
        assertEquals("hello", body[1].jsonObject["mes"]?.jsonPrimitive?.content)
        assertEquals(true, body[1].jsonObject["is_user"]?.jsonPrimitive?.content?.toBooleanStrictOrNull())
        assertEquals(false, body[2].jsonObject["is_user"]?.jsonPrimitive?.content?.toBooleanStrictOrNull())
    }

    // ── Part B1/B2: worldbook delete/rebind + chat insert/delete routes ──

    @Test
    fun `DELETE _api_worlds removes the book`() = runBlocking {
        store.saveWorldBook(WorldBook(id = "w1", name = "w1", entries = emptyList()))
        val response = router.route(VirtualApiRequest("DELETE", "/api/worlds/w1"))
        assertEquals(200, response.status)
        assertTrue(store.listWorldBooks().none { it.id == "w1" })
    }

    @Test
    fun `POST _api_worldinfo_disabled saves the activation set`() = runBlocking {
        val response = router.route(VirtualApiRequest(
            "POST",
            "/api/worldinfo/disabled",
            body = """{"ids":["w1","w2"]}""",
        ))
        assertEquals(200, response.status)
        assertEquals(setOf("w1", "w2"), store.readDisabledWorldIds())
    }

    @Test
    fun `POST _api_chats id_messages_insert inserts at index`() = runBlocking {
        saveSessionFor("Char")
        val response = router.route(VirtualApiRequest(
            "POST",
            "/api/chats/chat-Char/messages/insert",
            body = """{"message":{"id":"m2","role":"system","name":"system","content":"插入","createdAtMillis":5},"before":0}""",
        ))
        assertEquals(200, response.status)
        val session = store.readChatSession("chat-Char")
        assertEquals(2, session.messages.size)
        assertEquals("插入", session.messages[0].content)
    }

    @Test
    fun `POST _api_chats id_messages_delete removes listed ids`() = runBlocking {
        saveSessionFor("Char")
        val response = router.route(VirtualApiRequest(
            "POST",
            "/api/chats/chat-Char/messages/delete",
            body = """{"message_ids":["m1"]}""",
        ))
        assertEquals(200, response.status)
        assertTrue(store.readChatSession("chat-Char").messages.isEmpty())
    }

    @Test
    fun `message batch persists hidden variables and extra in one write`() = runBlocking {
        saveSessionFor("Char")
        val response = router.route(VirtualApiRequest(
            "POST", "/api/chats/chat-Char/messages/insert",
            body = """{"messages":[
                {"id":"a","role":"system","name":"system","content":"narration","createdAtMillis":5,
                 "variables":[{"hp":5}],"metadata":{"type":"narrator"}},
                {"id":"b","role":"assistant","name":"Char","content":"hidden","createdAtMillis":6,
                 "isHidden":true,"metadata":{"custom":3}}
            ],"before":0}""",
        ))
        assertEquals(200, response.status)
        val messages = store.readChatSession("chat-Char").messages
        assertEquals(listOf("a", "b", "m1"), messages.map { it.id })
        assertEquals("5", messages[0].variables[0].jsonObject["hp"]?.jsonPrimitive?.content)
        assertEquals("narrator", messages[0].raw["extra"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertTrue(messages[1].isHidden)
        assertEquals("3", messages[1].raw["extra"]?.jsonObject?.get("custom")?.jsonPrimitive?.content)
    }

    @Test
    fun `invalid message batch never inserts a partial prefix`() = runBlocking {
        saveSessionFor("Char")
        val response = router.route(VirtualApiRequest(
            "POST", "/api/chats/chat-Char/messages/insert",
            body = """{"messages":[
                {"id":"a","role":"assistant","name":"Char","content":"valid","createdAtMillis":5},
                {"id":"b","role":"invalid"}
            ],"before":0}""",
        ))
        assertEquals(400, response.status)
        assertEquals(listOf("m1"), store.readChatSession("chat-Char").messages.map { it.id })
    }

    @Test
    fun `message mutations return not found for missing sessions`() = runBlocking {
        val insert = router.route(VirtualApiRequest("POST", "/api/chats/missing/messages/insert",
            body = """{"messages":[],"before":0}"""))
        assertEquals(404, insert.status)
        val delete = router.route(VirtualApiRequest("POST", "/api/chats/missing/messages/delete",
            body = """{"message_ids":["m1"]}"""))
        assertEquals(404, delete.status)
    }

    @Test
    fun `tavern helper regex patch survives native reread without losing card fields`() = runBlocking {
        store.saveCharacter(CharacterCard(id = "regex-char", name = "Regex", description = "keep description",
            raw = json.parseToJsonElement("""{"data":{"extensions":{"custom":{"keep":true}}}}""").jsonObject))
        val response = router.route(VirtualApiRequest(
            "POST", "/api/characters/regex-char/tavern-helper",
            body = """{"regex_scripts":[{"id":"r","scriptName":"rule","findRegex":"a","replaceString":"b","placement":[2]}]}""",
        ))
        assertEquals(200, response.status)
        val reread = router.route(VirtualApiRequest("GET", "/api/characters/regex-char/regex"))
        val regex = json.parseToJsonElement(reread.body).jsonObject["regex_scripts"]!!.jsonArray[0].jsonObject
        assertEquals("a", regex["findRegex"]?.jsonPrimitive?.content)
        val card = store.readCharacter("regex-char")
        assertEquals("keep description", card.description)
        assertEquals("true", card.raw["data"]!!.jsonObject["extensions"]!!.jsonObject["custom"]!!.jsonObject["keep"]!!.jsonPrimitive.content)
    }

    private class InMemorySecretStore : SecretStore {
        private val secrets = ConcurrentHashMap<String, String>()

        override suspend fun putSecret(id: String, value: String) {
            secrets[id] = value
        }

        override suspend fun readSecret(id: String): String? = secrets[id]

        override suspend fun deleteSecret(id: String) {
            secrets.remove(id)
        }

        override suspend fun listSecretIds(): List<String> = secrets.keys.sorted()
    }

    private fun saveRequest(body: String) = VirtualApiRequest("POST", "/api/settings/save", body = body)

    @Test fun settingsRejectInvalidSecondModuleBeforeWritingFirst() = runBlocking {
        val settings = ExtensionSettingsStore(layout.extensions)
        val api = VirtualApiRouter(store, ProviderRegistry(emptyList()), secretStore, settings)
        val result = api.route(saveRequest("""{"EjsTemplate":{"enabled":false},"tavern_helper":{"macro":1}}"""))
        assertEquals(400, result.status)
        assertTrue(settings.readEjsTemplateSettings().enabled)
        assertTrue(settings.listExtensionIds().isEmpty())
    }

    @Test fun settingsDoNotClaimSuccessWhenUnavailable() = runBlocking {
        assertEquals(503, router.route(saveRequest("""{"EjsTemplate":{}}""")).status)
        assertEquals(200, router.route(saveRequest("""{"unrelated":42}""")).status)
    }

    @Test fun settingsPartialWritesReturnFailureAndExposePersistedState() = runBlocking {
        val settings = ExtensionSettingsStore(layout.extensions)
        val api = VirtualApiRouter(store, ProviderRegistry(emptyList()), secretStore, settings)
        var applied: CompatSettings? = null
        settings.compat.onApplied = { applied = it }
        Files.createDirectories(layout.extensions)
        Files.write(layout.extensions.resolve("tavern_helper"), byteArrayOf(1))
        val result = api.route(saveRequest("""{"EjsTemplate":{"enabled":false},"tavern_helper":{"macro":{"enabled":false}}}"""))
        assertEquals(500, result.status)
        assertTrue(result.body.contains("partial"))
        assertEquals(false, settings.readEjsTemplateSettings().enabled)
        assertTrue(settings.readTavernHelperSettings().macro.enabled)
        assertEquals(CompatSettings(settings.readEjsTemplateSettings(), settings.readTavernHelperSettings()), applied)
    }

    @Test fun settingsPatchKeepsOmittedFieldsIncludingNestedValues() = runBlocking {
        val settings = ExtensionSettingsStore(layout.extensions)
        val api = VirtualApiRouter(store, ProviderRegistry(emptyList()), secretStore, settings)
        settings.saveSettings("tavern_helper", json.parseToJsonElement(
            """{"listener":{"duration":123,"custom":4}}""").jsonObject)
        assertEquals(200, api.route(saveRequest("""{"EjsTemplate":{"enabled":false},"tavern_helper":{"listener":{"enabled":true}}}""")).status)
        assertEquals(200, api.route(saveRequest("""{"EjsTemplate":{"debug_enabled":true}}""")).status)
        val fresh = ExtensionSettingsStore(layout.extensions)
        assertEquals(false, fresh.readEjsTemplateSettings().enabled)
        assertTrue(fresh.readEjsTemplateSettings().debugEnabled)
        assertEquals(123, fresh.readTavernHelperSettings().listener.duration)
        assertEquals("4", fresh.getSettings("tavern_helper").getValue("listener").jsonObject.getValue("custom").toString())
        val read = api.route(VirtualApiRequest("POST", "/api/settings/get"))
        assertEquals("false", json.parseToJsonElement(read.body).jsonObject.getValue("EjsTemplate").jsonObject.getValue("enabled").toString())
    }

    @Test fun settingsSerializeUiAndApiAndPropagateCancellation() = runBlocking {
        val settings = ExtensionSettingsStore(layout.extensions)
        val api = VirtualApiRouter(store, ProviderRegistry(emptyList()), secretStore, settings)
        val changes = mutableListOf<CompatSettings>()
        settings.compat.onApplied = { changes.add(it) }
        val ui = async { settings.compat.save(ejs = EjsTemplateSettings(enabled = false)) }
        val saved = api.route(saveRequest("""{"tavern_helper":{"macro":{"enabled":false}}}"""))
        ui.await()
        assertEquals(200, saved.status)
        val both = CompatSettings(settings.readEjsTemplateSettings(), settings.readTavernHelperSettings())
        assertEquals(false, both.helper.macro.enabled)
        assertEquals(false, both.ejs.enabled)
        assertEquals(both, changes.last())
        assertEquals(both, settings.compat.state.value)
        settings.compat.onApplied = { throw kotlinx.coroutines.CancellationException("test cancellation") }
        try {
            api.route(saveRequest("""{"EjsTemplate":{"enabled":true}}"""))
            org.junit.Assert.fail("Cancellation was converted to an HTTP response")
        } catch (expected: kotlinx.coroutines.CancellationException) {
            assertEquals("test cancellation", expected.message)
        }
    }
}

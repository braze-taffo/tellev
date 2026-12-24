package app.tellev.core.plugin

import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.wechat.WechatStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedPluginDataTest {
    @get:Rule val temp = TemporaryFolder()

    private suspend fun ready() = ParityFixture(temp).apply { start(); install() }

    @Test fun thirdPartyCreatesAndEditsCardsAndPreservesForeignFields() = runBlocking {
        with(ready()) {
            val service = Services.HOST_LIBRARY
            val id = call(service, """{"action":"character.import","data":{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"Test","description":"Before","extensions":{"other_tool":{"score":17}}}}}""").string("id")
            val read = """{"action":"character.read","id":"$id"}"""
            val rev = call(service, read).string("revision")
            val update = """{"action":"character.update","id":"$id","revision":"$rev","patch":{"description":"After"}}"""
            grants.revoke(actor, CHARACTER_WRITE)
            denied("PERMISSION_DENIED") { call(service, update) }
            grants.grant(actor, CHARACTER_WRITE)
            call(service, update)
            denied("CONFLICT") { call(service, update) }
            val now = call(service, read)
            assertEquals("After", now.obj("data").string("description"))
            val exported = call(service, """{"action":"character.export","id":"$id"}""")
            assertTrue("other_tool" in exported.toString() && "17" in exported.toString())
            denied("CONFIRMATION_REQUIRED") {
                call(service, """{"action":"character.delete","id":"$id","revision":"${now.string("revision")}","confirm":false}""")
            }
            denied("SENSITIVE_FIELD") {
                call(service, """{"action":"character.create","data":{"name":"A","extensions":{"api_key":"example"}}}""")
            }
            denied("INVALID_PARAMS") { call(service, """{"action":"character.read","id":"../settings"}""") }
            assertEquals("After", f.dataStore.readCharacter(id).description)
        }
    }

    @Test fun draftEditsSourceAndPublishRequireSeparateGrantsAndRevisions() = runBlocking {
        with(ready()) {
            val service = Services.HOST_CREATION
            val draft = call(service, """{"action":"create","kind":"character","data":{"card":{"name":"Mira","description":"First"}}}""")
            val id = draft.string("id")
            val update = """{"action":"update","id":"$id","revision":"${draft.string("revision")}","patch":{"card":{"description":"Second"}}}"""
            val rev = call(service, update).string("revision")
            denied("CONFLICT") { call(service, update) }
            val source = call(service, """{"action":"source.write","id":"$id","revision":"$rev","text":"Notes"}""")
            assertEquals("Notes", call(service, """{"action":"source.read","id":"$id"}""").string("text"))
            val publish = """{"action":"publish","kind":"character","id":"$id","revision":"${source.string("revision")}"}"""
            grants.revoke(actor, CHARACTER_WRITE)
            denied("PERMISSION_DENIED") { call(service, publish) }
            grants.grant(actor, CHARACTER_WRITE)
            val artifact = call(service, publish).string("artifactId")
            assertEquals("Mira", f.dataStore.readCharacter(artifact).name)
            assertEquals("Second", f.dataStore.readCharacter(artifact).description)
            denied("CONFLICT") { call(service, publish) }
            grants.revoke(actor, CREATION_READ)
            denied("PERMISSION_DENIED") { call(service, """{"action":"read","id":"$id"}""") }
        }
    }

    @Test fun worldBookAndPresetGrantsAreNotImpliedByCharacterAccess() = runBlocking {
        with(ready()) {
            val service = Services.HOST_LIBRARY
            for ((kind, permission) in listOf("worldbook" to WORLDBOOK_READ, "preset" to PRESET_READ)) {
                val create = if (kind == "worldbook") """{"action":"worldbook.create","data":{"name":"City"}}"""
                    else """{"action":"preset.create","name":"City","data":{"temperature":0.5}}"""
                val id = call(service, create).string("id")
                val read = """{"action":"$kind.read","id":"$id"}"""
                val rev = call(service, read).string("revision")
                grants.revoke(actor, permission)
                denied("PERMISSION_DENIED") { call(service, read) }
                grants.grant(actor, permission)
                call(service, """{"action":"$kind.delete","id":"$id","revision":"$rev","confirm":true}""")
                assertTrue(call(service, """{"action":"$kind.list"}""").getValue("items").jsonArray.none { it.jsonObject.string("id") == id })
            }
        }
    }

    @Test fun conversationCanEditSavedHistoryButCannotWriteWithAnOldRevision() = runBlocking {
        with(ready()) {
            val service = Services.HOST_CONVERSATION
            val id = "session_parity"
            f.dataStore.saveChatSession(ChatSession(id, "Local", null, null, emptyList()))
            val history = """{"action":"history","sessionId":"$id"}"""
            val rev = call(service, history).string("revision")
            val append = """{"action":"message.append","sessionId":"$id","revision":"$rev","name":"A","role":"user","content":"First"}"""
            call(service, append)
            denied("CONFLICT") { call(service, append) }
            val saved = call(service, history)
            val msg = saved.getValue("items").jsonArray.single().jsonObject
            val edit = """{"action":"message.edit","sessionId":"$id","revision":"${saved.string("revision")}","messageId":"${msg.string("id")}","content":"Edited"}"""
            grants.revoke(actor, CHAT_WRITE)
            denied("PERMISSION_DENIED") { call(service, edit) }
            grants.grant(actor, CHAT_WRITE)
            call(service, edit)
            assertEquals("Edited", f.dataStore.readChatSession(id).messages.single().content)
        }
    }

    @Test fun nativeAndPluginPhoneEditsShareLegacyRepairsAndRetainCallMetadata() = runBlocking {
        with(ready()) {
            val store = WechatStore(f.dataStore.layout)
            val phone = PhoneDocuments(store)
            val file = f.dataStore.layout.root.resolve("wechat/upgraded.json").toFile()
            requireNotNull(file.parentFile).mkdirs()
            file.writeText("""
                {
                  "userInfo":{"nickname":"Me"},
                  "contacts":[{"id":"p1","nickname":"Friend","callBackgroundPath":"private-bg.jpg"}],
                  "chats":[{"id":"c1","type":"single","contactId":"p1","messages":[
                    {"id":"u1","senderId":"me","type":"text","text":"Hello","createdAtMillis":1},
                    {"id":"q1","senderId":"me","senderName":"Me","type":"quote","text":"Reply",
                     "quoteText":"Hello","fromAi":true,"createdAtMillis":2}
                  ]}],
                  "sessionSettings":{"worldBookExtraEntries":{"book":["entry"]}},
                  "relationships":{"p1":{"contactId":"p1","extra":true},"former":{"contactId":"former"}},
                  "videoCalls":[{"id":"call","contactId":"p1","direction":"out","startedAtMillis":1,
                    "endedAtMillis":2,"durationSec":1,"framePaths":["private-call.jpg"],
                    "xrayFramePaths":["private-alternate.jpg"],"customNote":"retained"}]
                }
            """.trimIndent())
            val initial = phone.read("upgraded")
            val data = initial.obj("data")
            assertFalse("private-" in data.toString())
            assertEquals("p1", data.getValue("chats").jsonArray.single().jsonObject
                .getValue("messages").jsonArray.last().jsonObject.string("senderId"))
            val saved = phone.update("upgraded", buildJsonObject {
                put("revision", initial.string("revision"))
                put("patch", Json.parseToJsonElement("""{"userInfo":{"nickname":"New"}}"""))
            })
            assertEquals(saved.string("revision"), phone.read("upgraded").string("revision"))
            store.patch("upgraded") {
                it.copy(relationships = it.relationships - "former",
                    sessionSettings = it.sessionSettings?.copy(worldBookExtraEntries = emptyMap()))
            }
            val persisted = requireNotNull(store.readRaw("upgraded"))
            assertEquals("New", persisted.obj("userInfo").string("nickname"))
            assertEquals(setOf("p1"), persisted.obj("relationships").keys)
            assertTrue(persisted.obj("relationships").obj("p1").getValue("extra").jsonPrimitive.boolean)
            assertTrue(persisted.obj("sessionSettings").obj("worldBookExtraEntries").isEmpty())
            val video = persisted.getValue("videoCalls").jsonArray.single().jsonObject
            assertEquals("retained", video.string("customNote"))
            assertEquals("private-call.jpg", video.getValue("framePaths").jsonArray.single().jsonPrimitive.content)
        }
    }

    @Test fun phoneEditsKeepForeignDataAndNeverExposeOrAcceptDevicePaths() = runBlocking {
        with(ready()) {
            val store = WechatStore(f.dataStore.layout)
            val phone = PhoneDocuments(store)
            val file = f.dataStore.layout.root.resolve("wechat/phone.json").toFile()
            requireNotNull(file.parentFile).mkdirs()
            file.writeText("""{"newFlag":true,"userInfo":{"nickname":"Me","avatarPath":"private.jpg"},"contacts":[{"id":"other","nickname":"Other"},{"id":"a","nickname":"Solo","extra":"kept","avatarPath":"a.png"}]}""")
            val before = phone.read("phone")
            assertFalse("private.jpg" in before.toString())
            val saved = phone.update("phone", buildJsonObject {
                put("revision", before.string("revision"))
                put("patch", Json.parseToJsonElement("""{"contacts":[{"id":"a","nickname":"Changed"}],"userInfo":{"nickname":"New"}}"""))
            })
            assertFalse("a.png" in saved.toString())
            val doc = requireNotNull(store.readRaw("phone"))
            val contact = doc.getValue("contacts").jsonArray.single().jsonObject
            assertEquals("kept", contact.string("extra"))
            assertEquals("Changed", contact.string("nickname"))
            assertEquals("a.png", contact.string("avatarPath"))
            assertEquals("private.jpg", doc.obj("userInfo").string("avatarPath"))
            assertTrue(doc.getValue("newFlag").jsonPrimitive.boolean)
            denied("INVALID_PARAMS") {
                phone.update("phone", buildJsonObject {
                    put("revision", saved.string("revision"))
                    put("patch", Json.parseToJsonElement("""{"userInfo":{"avatarPath":"ignored"}}"""))
                })
            }
            assertEquals(doc, store.readRaw("phone"))
        }
    }
}

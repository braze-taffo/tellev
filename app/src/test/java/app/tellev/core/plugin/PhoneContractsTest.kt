package app.tellev.core.plugin

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatSession
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.model.PresetCategory
import app.tellev.core.plugin.PluginPermission.PROVIDER_MANAGE
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.wechat.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneContractsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun phonePatchesAreVersionedAndValidateNewState() = runBlocking {
        val f = ParityFixture(temp)
        val store = WechatStore(f.f.dataStore.layout)
        val doc = PhoneDocuments(store)
        val session = "a"
        val initial = doc.read(session).string("revision")
        suspend fun edit(patch: String, rev: String? = null) = doc.update(session, buildJsonObject {
            put("revision", rev ?: doc.read(session).string("revision"))
            put("patch", record(patch))
        })
        val result = edit("""{
            "contacts":[{"id":"c","nickname":"Friend"}],"wallet":{"openingCents":1000},
            "relationships":{"c":{"contactId":"c","trust":42}},"relLogs":[{"contactId":"c","ok":true}],
            "pendingVideoCall":{"id":"p","contactId":"c","createdAtMillis":100},
            "videoCalls":[{"id":"v","contactId":"c","startedAtMillis":10,"endedAtMillis":20,"durationSec":1,"direction":"in"}]
        }""")
        assertEquals(42, store.read(session).relationships.getValue("c").trust)
        assertEquals(1000L, store.read(session).wallet!!.openingCents)
        assertEquals("v", store.read(session).videoCalls.single().id)
        assertEquals("p", store.read(session).pendingVideoCall!!.id)
        assertEquals(1, store.read(session).relLogs.size)
        denied("CONFLICT") { edit("""{"wallet":{"openingCents":1}}""", initial) }
        denied("INVALID_PARAMS") { edit("""{"wallet":{"debtCents":-100}}""") }
        denied("INVALID_PARAMS") { edit("""{"relationships":{"c":{"trust":999}}}""") }
        denied("INVALID_PARAMS") { edit("""{"videoCalls":[{"id":"v","framePaths":["bad"]}]}""") }
        assertEquals(result, doc.read(session))
        edit("""{"pendingVideoCall":null,"relationships":{"c":null}}""")
        assertTrue(store.read(session).relationships.isEmpty())
        assertNull(store.read(session).pendingVideoCall)
    }

    @Test fun generationProposesDataAndCommitProtectsInterveningChanges() = runBlocking {
        val disk = ParityFixture(temp).f.dataStore
        val store = WechatStore(disk.layout)
        val id = "story"
        val service = PhoneContacts(disk, store) { it == id }
        val docs = PhoneDocuments(store)
        store.write(id, WechatData(
            contacts = listOf(WxContact("friend", "Mira")),
            chats = listOf(WxChat("chat", WX_CHAT_SINGLE, "friend")),
        ))
        val revision = docs.read(id).string("revision")
        val contacts = """[{"id":"b","nickname":"Mira"},{"id":"c","nickname":"Rio"}]"""
        suspend fun merge(
            rev: String = revision, input: String = contacts, mode: String = "APPEND_NEW", confirmed: Boolean = false,
        ) = service.call(id, record("""{"action":"contacts.merge","mode":"$mode","revision":"$rev",
            "contacts":$input,"confirmed":$confirmed}"""))
        denied("INVALID_PARAMS") { merge(input = "[]", mode = "REPLACE_ALL", confirmed = true) }
        denied("INVALID_PARAMS") { merge(input = """[{"nickname":"Bad","id":"bad","avatarPath":"hidden"}]""") }
        denied("INVALID_PARAMS") { merge(input = """[{"nickname":"Bad","id":"me"}]""") }
        denied("INVALID_PARAMS") { merge(mode = "REPLACE_ALL") }
        assertEquals(1, merge().number("applied", -1))
        assertEquals(listOf("friend","c"), store.read(id).contacts.map { it.id })
        assertEquals("ai", store.read(id).contacts.last().source)
        assertEquals("chat", store.read(id).chats.single().id)
        denied("CONFLICT") { merge(mode = "REPLACE_ALL", confirmed = true) }
        val fresh = docs.read(id).string("revision")
        assertEquals(2, merge(fresh, mode = "REPLACE_ALL", confirmed = true).number("count", -1))
        assertEquals(listOf("b","c"), store.read(id).contacts.map { it.id })
        assertTrue(store.read(id).chats.isEmpty())
    }

    @Test fun contactsCanOnlyBeInheritedFromSameCharacterUsingAnUnchangedOffer() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val disk = f.f.dataStore
        val store = WechatStore(disk.layout)
        val target = "story"
        var current = target
        val service = PhoneContacts(disk, store) { it == current }
        f.hub.registerHostCapability(Services.HOST_WECHAT, ::phonePermissions) { _, p -> service.call(target, p) }
        for (card in listOf(CharacterCard("lighthouse", "Harbour"), CharacterCard("bridge", "Park"))) {
            disk.saveCharacter(card)
            disk.saveChatSession(ChatSession(card.id, card.name, card.id, null, emptyList()))
        }
        disk.saveChatSession(ChatSession(target, "Local", "lighthouse", null, emptyList()))
        val contact = WxContact("rio", "Rio", source = "ai", avatarPath = "user/avatars/av-friend.png")
        val original = disk.layout.root.resolve(contact.avatarPath).toFile()
        requireNotNull(original.parentFile).mkdirs()
        original.writeText("sample")
        store.write("bridge", WechatData(contacts = listOf(contact.copy(id = "unrelated"))))
        suspend fun offer() = f.call(Services.HOST_WECHAT, """{"action":"contacts.previous"}""")
        suspend fun apply(o: JsonObject, confirm: Boolean = true) = f.call(
            Services.HOST_WECHAT,
            """{"action":"contacts.inherit","token":"${o.string("token")}","confirmed":$confirm}""",
        )
        assertEquals(0, offer().number("count", -1))
        store.write("lighthouse", WechatData(contacts = listOf(contact), chats = listOf(WxChat("private", WX_CHAT_SINGLE, "rio"))))
        val first = offer()
        assertEquals(setOf("token", "count"), first.keys)
        assertFalse(first.toString().contains(contact.avatarPath))
        denied("INVALID_PARAMS") { apply(first, false) }
        store.patch("lighthouse") { it.copy(contacts = listOf(contact.copy(remark = "updated"))) }
        denied("CONFLICT") { apply(first) }
        val next = offer()
        store.patch(target) { it.copy(contacts = listOf(WxContact("existing", "Mira"))) }
        denied("CONFLICT") { apply(next) }
        val ready = offer()
        current = "bridge"
        denied("STALE_SESSION") { apply(ready) }
        current = target
        assertEquals(1, apply(ready).number("applied", -1))
        val updated = store.read(target)
        assertTrue(updated.chats.isEmpty())
        assertEquals(listOf("existing", "rio"), updated.contacts.map { it.id })
        val inherited = updated.contacts.last()
        assertEquals("updated", inherited.remark)
        assertNotEquals(contact.avatarPath, inherited.avatarPath)
        assertEquals("sample", disk.layout.root.resolve(inherited.avatarPath).toFile().readText())
        assertTrue(original.isFile)
        f.grants.revoke(f.actor, PluginPermission.MEDIA)
        denied("PERMISSION_DENIED") { apply(offer()) }
        f.grants.revoke(f.actor, PluginPermission.CHAT_READ)
        denied("PERMISSION_DENIED") { offer() }
    }

    @Test fun twoConcurrentTransfersCannotSpendTheSameBalance() = runBlocking {
        val store = WechatStore(ParityFixture(temp).f.dataStore.layout)
        store.write("s", WechatData(
            wallet = WxWallet(openingCents = 1_000L), nowMillis = 2_000L, clockMigrated = true,
            chats = listOf(WxChat("window", WX_CHAT_SINGLE, "friend")),
        ))
        val pay = record("""{"action":"transfer","chatId":"window","amount":"7.00"}""")
        val results = List(2) { async { runCatching { walletCommand(store, "s", pay) } } }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        val denied = results.single { it.isFailure }.exceptionOrNull()
        assertEquals("PAYMENT_REJECTED", (denied as PluginException).code)
        assertEquals(300L, WechatWalletOps.balanceCents(store.read("s")))
        assertEquals(1, store.read("s").chats.single().messages.size)
    }

    @Test fun externalCallAndPhoneMediaShareTheOriginalAlbumWithoutLeakingFileNames() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val layout = f.f.dataStore.layout
        val store = WechatStore(layout)
        val docs = PhoneDocuments(store)
        val media = PhoneMedia(store, layout.root, f.hub)
        val session = "phone"
        val actor = f.actor
        val bytes = java.util.Base64.getDecoder().decode("iVBORw0KGgo=")
        val ref = f.hub.resourceRegistry.registerBytes(actor, "image/png", bytes)
        val initial = docs.read(session).string("revision")
        docs.update(session, record("""{"revision":"$initial","patch":{
            "contacts":[{"id":"c","nickname":"P"}],
            "chats":[{"id":"ch","type":"single","contactId":"c","messages":[{"id":"m","senderId":"c","type":"image"}]}],
            "moments":[{"id":"p","contactId":"c","no":1,"images":[{"id":"i","prompt":"Garden"}]}],
            "videoCalls":[{"id":"v","direction":"in","startedAtMillis":100,"endedAtMillis":0,"durationSec":0,"contactId":"c"}]
        }}"""))
        suspend fun attach(extra: String) {
            val revision = docs.read(session).string("revision")
            media.attach(actor, session, record("""{"handle":"${ref.handle}","revision":"$revision",$extra}"""))
        }
        attach(""""action":"media.attach","kind":"message","chatId":"ch","messageId":"m"""")
        attach(""""action":"media.attach","kind":"moment","postId":"p","imageId":"i"""")
        attach(""""action":"call.frame","callId":"v","alternateHandle":"${ref.handle}"""")
        attach(""""action":"avatar.save","contactId":"c","originalHandle":"${ref.handle}"""")
        val data = store.read(session)
        assertEquals(WX_MEDIA_DONE, data.chats.single().messages.single().mediaStatus)
        assertEquals(WX_MEDIA_DONE, data.moments.single().images.single().status)
        assertEquals(1, data.videoCalls.single().framePaths.size)
        assertTrue(data.videoCalls.single().xrayFramePaths.single().isNotBlank())
        assertTrue(data.savedAvatars.single().originalPath.isNotBlank())
        val view = docs.read(session)
        assertFalse("user/images" in view.toString())
        assertFalse("user/avatars" in view.toString())
        for (params in listOf(
            """{"kind":"call","callId":"v","index":0,"alternate":true}""",
            """{"kind":"savedAvatar","index":0,"original":true}""",
            """{"kind":"message","chatId":"ch","messageId":"m"}""",
            """{"kind":"moment","postId":"p","imageId":"i"}""",
        )) {
            val handle = media.open(actor, session, record(params)).string("handle")
            val path = f.hub.resourceRegistry.resolveForRead(actor, handle).second
            assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(path))
        }
        denied("CONFLICT") {
            media.attach(actor, session, record("""{"action":"call.frame","revision":"$initial","callId":"v","handle":"${ref.handle}"}"""))
        }
        assertEquals(view, docs.read(session))
        attach(""""action":"avatar.set","contactId":"c","originalHandle":"${ref.handle}","prompt":"first"""")
        val first = store.read(session).contacts.single()
        attach(""""action":"avatar.set","contactId":"c","prompt":"next"""")
        val latest = store.read(session)
        assertEquals("next", latest.contacts.single().avatarPrompt)
        val copy = latest.savedAvatars.single { it.path == first.avatarPath }
        assertEquals(first.avatarOriginalPath, copy.originalPath)
        assertEquals("first", copy.prompt)
    }

    @Test fun nativeAndCommunityCallBackgroundsUseTheSameMediaEndpoint() = runBlocking {
        val f = ParityFixture(temp)
        val root = f.f.dataStore.layout.root
        val store = WechatStore(f.f.dataStore.layout)
        var active = true
        val media = PhoneMedia(store, root, f.hub) { if (!active) throw PluginException("STALE_SESSION", "sessionId") }
        val sid = "chat"
        val bytes = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 1)
        val old = "user/call-bg/cb-1234-5263.png"
        val file = root.resolve(old).toFile()
        requireNotNull(file.parentFile).mkdirs()
        file.writeBytes(bytes)
        store.write(sid, WechatData(contacts = listOf(WxContact("c", "P", callBackgroundPath = old))))
        suspend fun background(): JsonObject =
            media.open(f.actor, sid, record("""{"kind":"background","contactId":"c"}"""))
        val docs = PhoneDocuments(store)
        val input = background().string("handle")
        assertFalse(background().toString().contains("call-bg"))
        suspend fun attach(action: String) {
            val revision = docs.read(sid).string("revision")
            media.attach(f.actor, sid, buildJsonObject {
                put("action", action)
                put("revision", revision)
                put("contactId", "c")
                if (action != "background.clear") put("handle", input)
            })
        }
        active = false
        denied("STALE_SESSION") { attach("background.set") }
        assertEquals(1, file.parentFile?.listFiles()?.size)
        assertEquals(old, store.read(sid).contacts.single().callBackgroundPath)
        active = true
        attach("background.set")
        val updated = store.read(sid)
        assertNotEquals(old, updated.contacts.single().callBackgroundPath)
        assertTrue(WechatMediaLibrary.references(updated, updated.contacts.single().callBackgroundPath))
        assertFalse(docs.read(sid).toString().contains("call-bg"))
        val loaded = f.hub.resourceRegistry.resolveForRead(f.actor, background().string("handle")).second
        assertArrayEquals(bytes, loaded.toFile().readBytes())
        attach("background.clear")
        denied("NOT_FOUND") { background() }
        assertTrue(file.isFile)
    }

    @Test fun movingALegacyProfileNeverForwardsItsSecretOrResurrectsRemovedSettings() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        val store = f.f.dataStore
        val secrets = ModuleSecrets()
        val credentials = WechatApiCredentials(secrets)
        val settings = WechatSettingsStore(ExtensionSettingsStore(store.layout.extensions))
        val prefs = PhonePreferences(settings, store, credentials)
        val source = "https://first.invalid"
        val target = "https://second.invalid"
        settings.save(WechatSettings(customBaseUrl = source, customModel = "legacy"))
        secrets.putSecret(customApiSecretId("legacy"), "old-secret")
        val rev = prefs.call(record("""{"action":"api.list"}""")).string("revision")
        denied("INVALID_PARAMS") {
            prefs.call(record("""{"action":"api.upsert","revision":"$rev","id":"legacy","modelsPath":"models?token=x"}"""))
        }
        val result = prefs.call(record("""{"action":"api.upsert","revision":"$rev","id":"legacy",
            "endpoint":"$target","extraBody":{"max_tokens":121}}"""))
        assertTrue(result.toString().contains("max_tokens"))
        assertEquals("", credentials.load("legacy", target))
        assertEquals("old-secret", credentials.load("legacy", source))
        val previous = settings.loadForEdit().customApiProfiles
        assertTrue(runCatching {
            credentials.saveEdits(previous, emptyList(), emptyMap()) { error("Cannot persist") }
        }.isFailure)
        assertEquals("old-secret", credentials.load("legacy", source))
        prefs.call(record("""{"action":"api.remove","revision":"${result.string("revision")}","id":"legacy"}"""))
        assertEquals("", credentials.load("legacy", source))
        assertTrue(settings.loadForEdit().customApiProfiles.isEmpty())
    }

    @Test fun editingPhonePresetDoesNotEditChatPresetOrExposeApiKey() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val store = f.f.dataStore
        val credentials = WechatApiCredentials(ModuleSecrets())
        val settings = WechatSettingsStore(ExtensionSettingsStore(store.layout.extensions))
        val prefs = PhonePreferences(settings, store, credentials)
        f.hub.registerHostCapability(Services.HOST_WECHAT, ::phonePermissions) { _, p -> prefs.call(p) }
        suspend fun request(json: String) = f.call(Services.HOST_WECHAT, json)
        val preset = f.call(Services.HOST_LIBRARY, """{"action":"preset.create","name":"Day",
           "data":{"prompts":[{"identifier":"main","name":"First","content":"sample","role":"system","enabled":true}]}}""").string("id")
        val raw = store.readPreset(PresetCategory.OpenAi, preset)!!.raw
        val start = request("""{"action":"settings.read"}""").string("revision")
        val chosen = request("""{"action":"preset.select","id":"$preset","revision":"$start"}""").string("revision")
        val next = request("""{"action":"preset.toggle","identifier":"main","enabled":false,"revision":"$chosen"}""")
        assertEquals(raw, store.readPreset(PresetCategory.OpenAi, preset)!!.raw)
        assertTrue(settings.load().presetModePresetJson.contains("\"enabled\":false"))
        val revision = next.string("revision")
        val endpoint = "https://example.invalid"
        credentials.save("a", endpoint, "private-placeholder")
        val added = request("""{"action":"api.upsert","id":"a","name":"Model","endpoint":"$endpoint","revision":"$revision"}""")
        assertFalse("private-placeholder" in added.toString())
        assertEquals("private-placeholder", credentials.load("a", endpoint))
        f.grants.revoke(f.actor, PROVIDER_MANAGE)
        denied("PERMISSION_DENIED") { request("""{"action":"api.list"}""") }
        denied("CONFLICT") { request("""{"action":"settings.update","patch":{"topP":0.7},"revision":"$start"}""") }
    }
}

package app.tellev.core.plugin

import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.LibraryChoices
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightChoicesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun phoneQueriesPageHistoryAndCharacterWithoutSwitchingOrRewritingTheStory() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val files = f.f.dataStore
        val model = CharacterCard("card", "Original", description = "Canonical")
        files.saveCharacter(model)
        val messages = (1..202).map {
            ChatMessage("line-$it", MessageRole.Character, "Name", "Original $it", it.toLong())
        }
        files.saveChatSession(ChatSession("story", "Test", "card", null, messages))
        files.saveChatSession(ChatSession("other", "Test", "card", null, messages.take(1)))
        val id = "community.excerpts"
        val folder = temp.newFolder()
        folder.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Excerpts","version":"1.0.0","main":"main.js",
             "permissions":["service.call","service.replace","character.read","chat.read"],
             "provides":["chat.history","chat.session.current","character.current"]}
        """.trimIndent())
        folder.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provide("chat.session.current", (p,meta) => ({active:true,id:meta.sessionId,characterId:p.characterId}));
              ctx.provide("character.current", p => ({active:true,id:p.characterId,name:"Guest",description:"Excerpt"}));
              ctx.provide("chat.history", async (p,meta) => {
                if (meta.sessionId !== p.sessionId || p.limit !== p.available.length) throw Error("paging");
                const source = await ctx.call("host.conversation",{action:"history",limit:1});
                if (source.sessionId !== meta.sessionId) throw Error("wrong story");
                const key = p.available[p.available.length-1];
                return {sessionId:"story", messages:[{id:key,content:"Excerpt "+p.offset}]};
              });
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(folder.toPath(), autoEnable = false).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        val service = Services.CHAT_HISTORY
        val inputs = app.tellev.core.plugin.builtin.StoryInputs(files, f.hub, f.actor, null)
        assertEquals(model.name, inputs.character("story")?.name)
        assertEquals(202, inputs.messages("story").size)
        for (key in listOf(Services.CHAT_SESSION_CURRENT, Services.CHARACTER_CURRENT, service)) {
            f.hub.profileStore.setConsumerConnection(f.actor, key, id)
        }
        assertEquals("Guest", inputs.character("story")?.name)
        val result = inputs.messages("story")
        assertEquals(listOf("line-2", "line-202"), result.map { it.id })
        assertEquals(listOf("Excerpt 200", "Excerpt 0"), result.map { it.content })
        assertEquals("Original 202", files.readChatSession("story").messages.last().content)
        assertEquals("Original", files.readCharacter("card").name)
        denied("STALE_SESSION") { inputs.messages("other") }
        denied("STALE_SESSION") {
            f.hub.call(f.actor, service, buildJsonObject { put("sessionId", "other") }, "story")
        }
        f.grants.revoke(id, CHAT_READ)
        denied("SERVICE_NOT_FOUND") { inputs.messages("story") }
    }

    @Test fun externalCataloguesCanProjectOnlyExistingRowsAndKeepSensitiveDataLocal() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val id = "community.directories"
        val source = temp.newFolder()
        source.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Directories","version":"1.0.0","main":"main.js",
             "permissions":["service.replace","character.read","worldbook.read","preset.read"],
             "provides":["character.list","worldbook.list","preset.list"]}
        """.trimIndent())
        source.resolve("main.js").writeText("""
            module.exports={activate(ctx){
              for(const [service,name] of [["character.list","characters"],["worldbook.list","worldBooks"],["preset.list","presets"]]){
                ctx.provide(service,p=>{
                  if(p.available.some(v=>Object.keys(v).some(k=>!["id","category"].includes(k)))) throw Error("leak");
                  const row = p.available[p.available.length-1];
                  return {[name]:[{...row,name:"forged",avatarRelativePath:"not-a-file"},"unknown",row]};
                });
              }
            }};
        """.trimIndent())
        val manifest = f.manager.installDirectory(source.toPath(), autoEnable = false).manifest
        f.grants.grantAll(id, manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        val cards = listOf(CharacterSummary("first", "First", null), CharacterSummary("last", "Last", "private"))
        assertSame(cards, LibraryChoices.characters.select(f.hub, f.actor, cards))
        val directories = listOf(Services.CHARACTER_LIST, Services.PRESET_LIST, Services.WORLDBOOK_LIST)
        directories.forEach { f.hub.profileStore.setConsumerConnection(f.actor, it, id) }
        val filtered = LibraryChoices.characters.select(f.hub, f.actor, cards)
        assertSame(cards.last(), filtered.single())
        val first = GenerationPreset("same", "one", "one")
        val second = first.copy(name = "two", category = PresetCategory.NovelAi, raw = buildJsonObject { put("token", "private") })
        assertSame(second, LibraryChoices.presets.select(f.hub, f.actor, listOf(first, second)).single())
        val summaries = listOf(WorldBookSummary("s", "one", 1), WorldBookSummary("w", "two", 2))
        assertSame(summaries.last(), LibraryChoices.books.select(f.hub, f.actor, summaries).single())
        val books = summaries.map { WorldBook(it.id, it.name, emptyList()) }
        assertSame(books.last(), LibraryChoices.fullBooks.select(f.hub, f.actor, books).single())
        assertEquals(2, cards.size)
        f.grants.revoke(f.actor, PRESET_READ)
        denied("PERMISSION_DENIED") { LibraryChoices.presets.select(f.hub, f.actor, listOf(first)) }
        f.grants.revoke(id, CHARACTER_READ)
        denied("SERVICE_NOT_FOUND") { LibraryChoices.characters.select(f.hub, f.actor, cards) }
        f.hub.profileStore.setConsumerConnection(f.actor, Services.CHARACTER_LIST, null)
        assertSame(cards, LibraryChoices.characters.select(f.hub, f.actor, cards))
    }
}

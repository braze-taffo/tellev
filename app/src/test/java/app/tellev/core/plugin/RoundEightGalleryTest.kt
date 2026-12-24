package app.tellev.core.plugin

import app.tellev.core.media.*
import app.tellev.core.model.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.wechat.*
import app.tellev.feature.plugins.parseTabs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class RoundEightGalleryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun selectedGalleryCanFilterAndDeleteTheSameStoryWithoutPhoneAccess() = runBlocking {
        val fx = ParityFixture(temp)
        val store = fx.f.dataStore
        val media = MediaGenerationStore(store.layout)
        val phones = WechatStore(store.layout)
        val first = ChatSession("story", "Local", null, null,
            listOf(ChatMessage("m", MessageRole.Assistant, "A", "Hi", 1L)))
        var active = first
        val gallery = Gallery(fx.hub, store, phones) { active }
        val service = Services.MEDIA_LIBRARY
        fx.hub.registerHostCapability(Services.HOST_GALLERY, { domainPermissions(service, it) }, gallery::perform)
        fx.manager.registerModule(service, "Gallery", setOf(MEDIA, CHAT_READ, CHAT_WRITE), handler = gallery::perform)
        fx.start()
        fx.install()
        fx.grants.revoke(fx.actor, WECHAT_READ)
        store.saveChatSession(first)
        for (n in 1..2) {
            val path = "user/images/mag-gal-$n.png"
            Files.createDirectories(store.layout.root.resolve(path).parent)
            Files.write(store.layout.root.resolve(path), byteArrayOf(1, 2, 3, 4))
            media.upsert(MediaRecord("r$n", first.id, "m", n, "hash$n", "image$n",
                status = MediaGenStatus.DONE, relativePath = path, createdAtMillis = n.toLong()))
        }
        gallery.attach { records -> records.mapNotNull { media.remove(it.sessionId, it.id) } }
        val full = gallery.album(fx.actor, first.id, "story")
        assertEquals(2, full.entries.size)
        val id = "community.filter"
        val dir = temp.newFolder()
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Filter","version":"1.0.0","main":"main.js",
             "provides":["media.library"],"permissions":["service.call","service.replace","media","chat.read","chat.write"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provide("media.library", async p => {
                const result = await ctx.call("host.gallery", p);
                if (p.action === "list") {
                  if (JSON.stringify(result).includes("user/images/")) throw Error("path leaked");
                  result.items = result.items.filter(row => row.recordId === "r2");
                }
                return result;
              });
            }};
        """.trimIndent())
        val plugin = fx.manager.installDirectory(dir.toPath())
        fx.grants.grantAll(id, plugin.manifest.permissions)
        fx.manager.setPluginEnabled(id, true)
        fx.hub.profileStore.setConsumerConnection(fx.actor, service, id)
        val album = gallery.album(fx.actor, first.id, "story")
        assertEquals("r2", album.floors.single().entries.single().recordId)
        val key = album.entries.single().galleryKey()
        val read = """{"action":"read","source":"story","sessionId":"story","id":"$key"}"""
        val handle = fx.call(Services.HOST_GALLERY, read).string("handle")
        assertEquals(4L, fx.hub.resourceRegistry.resolveForRead(fx.actor, handle).first.sizeBytes)
        denied("PERMISSION_DENIED") { fx.call(Services.HOST_GALLERY, read.replace("\"story\",\"session", "\"phone\",\"session")) }
        denied("NOT_FOUND") { fx.call(Services.HOST_GALLERY, read.replace(key, "mag-gal-1.png")) }
        active = first.copy(id = "other")
        denied("STALE_SESSION") { gallery.delete(fx.actor, "story", "story", album.entries) }
        active = first
        fx.grants.revoke(id, CHAT_WRITE)
        denied("PERMISSION_DENIED") { gallery.delete(fx.actor, "story", "story", album.entries) }
        assertEquals(2, media.read(first.id).size)
        fx.grants.grant(id, CHAT_WRITE)
        gallery.delete(fx.actor, first.id, "story", album.entries)
        assertEquals("r1", media.read(first.id).single().id)
        denied("NOT_FOUND") { fx.call(Services.HOST_GALLERY, read) }
    }

    @Test fun navigationAcceptsLocalPagesAndAlwaysAllowsManagement() {
        val tabs = parseTabs(record("""{"tabs":["world","world","invalid",
            {"page":"../escape","label":"No"},{"page":"more.html","label":"Extra"}]}"""),
            listOf("chat", "world", "extensions"), "demo.tabs", true)
        assertEquals(listOf("world", "more.html", "plugins"), tabs.map { it.route })
        assertEquals("demo.tabs", tabs[1].provider)
    }
}

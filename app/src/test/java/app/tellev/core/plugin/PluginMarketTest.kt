package app.tellev.core.plugin

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginMarketTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sample(version: String = "1.0.0", forgedReceipt: Boolean = false): Pair<MarketPlugin, ByteArray> {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun put(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            put("manifest.json", """{"id":"sample.letters","name":"Letters","version":"$version",
                "ui":"index.html","permissions":["ui.register","chat.read"]}""")
            put("index.html", "<h1>Letters</h1>")
            if (forgedReceipt) put(".tellev-market-owner", "example")
        }
        val data = bytes.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        return MarketPlugin("sample.letters", "Letters", version, "example", "",
            listOf("ui.register", "chat.read"), "1.7.0", digest, data.size) to data
    }

    private fun picker(
        id: String = "sample.digest",
        version: String = "1.0.0",
        replace: Boolean = true,
    ): Pair<MarketPlugin, ByteArray> {
        val permissions = listOf("ui.register", "service.call", "character.read", "chat.read", "chat.write",
            "storage", "settings.read", "settings.write") + if (replace) listOf("service.replace") else emptyList()
        val words = permissions.joinToString(",") { "\"$it\"" }
        val manifest = """{"id":"$id","name":"Digest","version":"$version","minHostVersion":"2.0.0",
            "ui":"index.html","provides":["chat.picker.ui"],"requires":["character.list","chat.engine"],
            "permissions":[$words],"lifecycle":"on_demand"}"""
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in mapOf("manifest.json" to manifest, "index.html" to "<h1>Digest</h1>")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        val data = bytes.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        return MarketPlugin(id, "Digest", version, "example", "", permissions, "2.0.0", digest, data.size) to data
    }

    @Test fun oneConsentAppliesMarketPickerWithoutChangingDependenciesOrOverrides() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val (item, bytes) = picker()
        val service = "chat.picker.ui"
        val store = hub.profileStore
        store.setConsumerConnection("other.consumer", service, "other.plugin")
        val before = store.activeProfile()
        var count = 0
        val installed = manager.installFromMarket(item, bytes) { review ->
            count++
            assertEquals(setOf(service), review.replacements)
            assertEquals(item.permissions.toSet(), review.missing.map { it.wireName }.toSet())
            assertNull(manager.getPluginManifest(item.id))
            assertEquals(before, store.activeProfile())
            true
        }
        assertNotNull(installed)
        assertEquals(1, count)
        assertEquals(item.id, hub.resolveProviderId(service))
        assertEquals(before.globalConnections + (service to item.id), store.activeProfile().globalConnections)
        assertEquals(before.consumerConnections, store.activeProfile().consumerConnections)
        assertTrue(installed!!.manifest.permissions.all { hub.permissionStore.isGranted(item.id, it) })
        manager.ensureActivated(item.id)
        assertEquals(item.id, hub.resolveProviderId(service))
        manager.setPluginEnabled(item.id, false)
        assertEquals(before.globalConnections, store.activeProfile().globalConnections)
    }

    @Test fun rejectedOrStaleReviewDoesNotInstallOrGrantAnything() = runBlocking {
        val manager = temp.pluginFixture().manager
        val (item, bytes) = picker()
        val store = manager.hub.profileStore
        val before = store.activeProfile()
        assertNull(manager.installAndApply(bytes.inputStream()) { false })
        assertEquals(before, store.activeProfile())
        var offered = false
        assertTrue(runCatching {
            manager.installFromMarket(item.copy(sha256 = "0".repeat(64)), bytes) { offered = true; true }
        }.isFailure)
        assertTrue(runCatching {
            manager.installAndApply(picker(replace = false).second.inputStream()) { offered = true; true }
        }.isFailure)
        assertFalse(offered)
        val stale = runCatching {
            manager.installAndApply(bytes.inputStream()) {
                store.setGlobalConnection("chat.picker.ui", "other.plugin")
                true
            }
        }.exceptionOrNull()
        assertEquals("STALE_REVIEW", (stale as PluginException).code)
        assertNull(manager.getPluginManifest(item.id))
        assertTrue(manager.hub.permissionStore.getRecord(item.id).granted.isEmpty())
    }

    @Test fun legacyInstallCanBeAppliedAndReplacedWithoutReinstallOrLosingManualChoice() = runBlocking {
        val manager = temp.pluginFixture().manager
        val hub = manager.hub
        val service = "chat.picker.ui"
        val (item, bytes) = picker()
        val before = hub.profileStore.activeProfile().globalConnections
        manager.installZip(bytes.inputStream())
        assertFalse(hub.permissionStore.isGranted(item.id, PluginPermission.CHAT_READ))
        assertFalse(manager.applyInstalled(item.id) { false })
        assertFalse(hub.permissionStore.isGranted(item.id, PluginPermission.CHAT_READ))
        assertTrue(manager.applyInstalled(item.id) { true })
        assertEquals(item.id, hub.resolveProviderId(service))
        val (next, data) = picker(id = "sample.alt")
        manager.installAndApply(data.inputStream()) { true }
        assertEquals(next.id, hub.resolveProviderId(service))
        manager.uninstallPlugin(next.id)
        assertEquals(item.id, hub.resolveProviderId(service))
        manager.setPluginEnabled(item.id, false)
        assertEquals(before, hub.profileStore.activeProfile().globalConnections)
        assertTrue(manager.applyInstalled(item.id) { true })
        hub.profileStore.setGlobalConnection(service, "custom.picker")
        manager.uninstallPlugin(item.id)
        assertEquals("custom.picker", hub.profileStore.activeProfile().globalConnections[service])
    }

    @Test fun decliningUpdatePreservesCurrentVersionAndRevokedPermissions() = runBlocking {
        val manager = temp.pluginFixture().manager
        val (entry, data) = picker()
        manager.installFromMarket(entry, data) { true }
        manager.hub.permissionStore.revoke(entry.id, PluginPermission.CHAT_READ)
        val (updated, bytes) = picker(version = "1.1.0")
        assertNull(manager.installFromMarket(updated, bytes) {
            assertEquals(setOf(PluginPermission.CHAT_READ), it.missing)
            false
        })
        assertFalse(manager.hub.permissionStore.isGranted(entry.id, PluginPermission.CHAT_READ))
        assertEquals(entry.version, manager.getPluginManifest(entry.id)?.version)
        assertTrue(manager.installFromMarket(updated, bytes) { true }!!.isUpgrade)
        assertTrue(manager.hub.permissionStore.isGranted(entry.id, PluginPermission.CHAT_READ))
    }

    @Test fun coverIsOptionalAndCannotChangePackageOrDirectRequestsElsewhere() {
        val (legacy, data) = sample()
        val json = Json.encodeToString(MarketPlugin.serializer(), legacy)
        assertFalse(json.contains("coverSha256"))
        assertNull(Json.decodeFromString<MarketPlugin>(json).coverUrl)
        val bytes = "test artwork".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val entry = Json.decodeFromString<MarketPlugin>(json.dropLast(1) + ""","coverSha256":"$hash"}""")
        assertEquals(PluginMarket.WEB + "api/cover/sample.letters/$hash", entry.coverUrl)
        assertTrue(entry.matchesCover(bytes))
        assertFalse(entry.matchesCover(data))
        assertFalse(legacy.matchesCover(bytes))
        assertNull(entry.copy(id = "../bad").coverUrl)
        assertNull(entry.copy(coverSha256 = "https://example.org/image").coverUrl)
        assertNull(entry.copy(coverSha256 = "").coverUrl)
        entry.verify(data)
    }

    @Test fun verifiesReviewAndPreservesOwnershipAndPermissions() = runBlocking {
        val manager = temp.pluginFixture().manager
        val (entry, data) = sample()
        val (next, updated) = sample("1.1.0")
        assertTrue(runCatching { manager.installMarket(entry.copy(sha256 = "0".repeat(64)), data) }.isFailure)
        assertTrue(runCatching { manager.installMarket(entry.copy(permissions = listOf("ui.register")), data) }.isFailure)
        assertTrue(runCatching { manager.installMarket(entry.copy(id = "other.id"), data) }.isFailure)
        assertFalse(manager.plugins.value.any { it.id == entry.id })
        manager.installMarket(entry, data)
        assertTrue(manager.plugins.value.single { it.id == entry.id }.enabled)
        assertFalse(manager.hub.permissionStore.isGranted(entry.id, PluginPermission.CHAT_READ))
        assertTrue(runCatching { manager.installMarket(next.copy(owner = "other"), updated) }.isFailure)
        assertTrue(manager.installMarket(next, updated).isUpgrade)
        assertTrue(runCatching { manager.installMarket(entry, data) }.isFailure)
        assertEquals("1.1.0", manager.plugins.value.single { it.id == entry.id }.manifest.version)
    }

    @Test fun releaseUpdatesPrereleasesButNeverDowngradesStable() {
        val stable = sample().first
        val beta = stable.copy(version = "1.0.0-beta.10")
        assertTrue(stable.isNewerThan(beta.version))
        assertFalse(beta.isNewerThan(stable.version))
        assertTrue(beta.isNewerThan("1.0.0-beta.2"))
        assertFalse(beta.isNewerThan("1.0.0-beta.11"))
    }

    @Test fun cannotClaimLocalInstallOrSupplyReceipt() = runBlocking {
        val manager = temp.pluginFixture().manager
        assertTrue(runCatching { manager.installZip(sample(forgedReceipt = true).second.inputStream()) }.isFailure)
        manager.installZip(sample().second.inputStream())
        val (next, updated) = sample("2.0.0")
        assertTrue(runCatching { manager.installMarket(next, updated) }.isFailure)
        assertEquals("1.0.0", manager.plugins.value.single { it.id == next.id }.manifest.version)
    }
}

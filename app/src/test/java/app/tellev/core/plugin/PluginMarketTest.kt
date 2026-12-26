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

package app.tellev.core.extension

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the ST-manifest permission normalisation contract: a manifest that
 * omits the tellev `permissions` key gets the low-risk ST compat defaults,
 * while any explicit declaration (including an empty array) is respected.
 *
 * The `declaresPermissions` flag mirrors what
 * `ExtensionsViewModel.scanInstalledExtensions` derives from the raw JSON:
 * `JsonObject.containsKey("permissions")` after parsing.
 */
class ExtensionManifestCompatPermissionsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `standard SillyTavern manifest without permissions gets compat defaults`() {
        val raw = """
        {
            "display_name": "酒馆助手",
            "loading_order": 100,
            "js": "dist/index.js",
            "author": "KAKAA",
            "version": "4.8.11",
            "homePage": "https://github.com/N0VI028/JS-Slash-Runner"
        }
        """.trimIndent()

        val decoded = json.decodeFromString(ExtensionManifest.serializer(), raw)
        // Standard ST manifests carry no tellev permission declaration.
        assertTrue(decoded.permissions.isEmpty())

        val declaresPermissions = json.parseToJsonElement(raw).jsonObject.containsKey("permissions")
        assertFalse(declaresPermissions)
        val manifest = decoded.withCompatDefaultPermissions(declaresPermissions)

        assertEquals(ST_COMPAT_DEFAULT_PERMISSIONS, manifest.permissions)
        assertTrue(manifest.allowsRuntimePermissionPrompt)
        assertTrue(ExtensionPermission.Storage in manifest.permissions)
        assertTrue(ExtensionPermission.UiPanel in manifest.permissions)
        assertTrue(ExtensionPermission.Clipboard in manifest.permissions)
        // High-risk permissions must never be implied for ST manifests.
        assertFalse(ExtensionPermission.Secrets in manifest.permissions)
        assertFalse(ExtensionPermission.ProviderRequest in manifest.permissions)
        assertFalse(ExtensionPermission.Network in manifest.permissions)
        // Normalisation must not disturb the rest of the manifest.
        assertEquals("酒馆助手", manifest.displayName)
        assertEquals("dist/index.js", manifest.js)
    }

    @Test
    fun `explicit empty permissions array stays empty and is not defaulted`() {
        val raw = """
        {
            "display_name": "Opt-Out Extension",
            "js": "dist/index.js",
            "permissions": []
        }
        """.trimIndent()

        val decoded = json.decodeFromString(ExtensionManifest.serializer(), raw)
        assertTrue(decoded.permissions.isEmpty())

        val declaresPermissions = json.parseToJsonElement(raw).jsonObject.containsKey("permissions")
        assertTrue(declaresPermissions)
        val manifest = decoded.withCompatDefaultPermissions(declaresPermissions)

        assertEquals(emptySet<ExtensionPermission>(), manifest.permissions)
        assertTrue(manifest.permissions.isEmpty())
        assertFalse(manifest.allowsRuntimePermissionPrompt)
    }

    @Test
    fun `explicit Storage permission is preserved without compat defaults`() {
        val raw = """
        {
            "display_name": "Storage Only Extension",
            "js": "dist/index.js",
            "permissions": ["Storage"]
        }
        """.trimIndent()

        val decoded = json.decodeFromString(ExtensionManifest.serializer(), raw)
        assertEquals(setOf(ExtensionPermission.Storage), decoded.permissions)

        val declaresPermissions = json.parseToJsonElement(raw).jsonObject.containsKey("permissions")
        assertTrue(declaresPermissions)
        val manifest = decoded.withCompatDefaultPermissions(declaresPermissions)

        assertEquals(setOf(ExtensionPermission.Storage), manifest.permissions)
        assertFalse(ExtensionPermission.UiPanel in manifest.permissions)
        assertFalse(ExtensionPermission.Clipboard in manifest.permissions)
        assertFalse(manifest.allowsRuntimePermissionPrompt)
    }

    @Test
    fun `prompt eligibility is transient and separate from the user's grant`() = runBlocking {
        val manifest = ExtensionManifest(id = "st-extension").withCompatDefaultPermissions(false)
        val permissionManager = ExtensionPermissionManager()
        for (permission in listOf(ExtensionPermission.Secrets, ExtensionPermission.ProviderRequest, ExtensionPermission.Network)) {
            assertFalse(permissionManager.hasPermission(manifest.id, permission))
            permissionManager.grantPermission(manifest.id, permission)
            assertTrue(permissionManager.hasPermission(manifest.id, permission))
            assertFalse(permission in manifest.permissions)
        }
        val encoded = json.encodeToString(ExtensionManifest.serializer(), manifest)
        assertFalse("allowsRuntimePermissionPrompt" in json.parseToJsonElement(encoded).jsonObject)
        val forged = json.decodeFromString(ExtensionManifest.serializer(), """{"permissions":[],"allowsRuntimePermissionPrompt":true}""")
        assertFalse(forged.withCompatDefaultPermissions(true).allowsRuntimePermissionPrompt)
    }
}

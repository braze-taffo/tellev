package app.tellev.core.wechat

import app.tellev.core.security.SecretStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WechatApiCredentialsTest {
    private val values = mutableMapOf<String, String>()
    private val credentials = WechatApiCredentials(object : SecretStore {
        override suspend fun readSecret(id: String) = values[id]
        override suspend fun putSecret(id: String, value: String) { values[id] = value }
        override suspend fun deleteSecret(id: String) { values.remove(id) }
        override suspend fun listSecretIds() = values.keys.toList()
    })

    @Test fun legacyKeyBindsOnceAndDoesNotMoveWithAnImportedProfileId() = runBlocking {
        val id = WX_API_LEGACY_PROFILE_ID
        values[WX_CUSTOM_API_KEY_SECRET_ID] = "legacy-test"
        assertEquals("legacy-test", credentials.load(id, " https://one.invalid/v1/ "))
        assertEquals("legacy-test", credentials.load(id, "https://one.invalid/v1"))
        assertEquals("", credentials.load(id, "https://two.invalid/v1"))
        assertEquals("", credentials.load(id, "https://one.invalid/other"))
        assertEquals("", credentials.load(id, ""))
        assertEquals("legacy-test", credentials.load(id, "https://one.invalid/v1"))
    }

    @Test fun savingTwoDraftsAndRemovingOneLeavesTheOtherKeyUntouched() = runBlocking {
        val a = WxCustomApiProfile("a", "One", "https://one.invalid")
        val b = WxCustomApiProfile("b", "Two", "https://two.invalid")
        val both = listOf(a, b)
        credentials.saveEdits(emptyList(), both, mapOf("a" to "alpha", "b" to "beta"))
        credentials.saveEdits(both, both, mapOf("a" to "first"))
        assertEquals("first", credentials.load(a.id, a.baseUrl))
        assertEquals("", credentials.load(b.id, a.baseUrl))
        credentials.saveEdits(both, listOf(b), mapOf("a" to "stale"))
        assertFalse(values.containsKey(customApiSecretId(a.id)))
        assertEquals("beta", credentials.load(b.id, b.baseUrl))
        credentials.saveEdits(listOf(b), listOf(b.copy(baseUrl = "")), mapOf("b" to ""))
        assertTrue(values.isEmpty())
    }

    @Test fun onlyPathsOnTheConfiguredOriginCanUseTheProfile() {
        val base = "https://one.invalid/v1"
        assertTrue(WechatApiCredentials.validEndpoint(base, "models", "/chat/completions"))
        assertTrue(WechatApiCredentials.validEndpoint(base, "https://one.invalid/v1/chat/completions"))
        for (path in listOf("https://two.invalid/v1", "http://one.invalid/v1", "//two.invalid",
            "https://one.invalid:8443/v1", "https://user@one.invalid", "bad\npath")) {
            assertFalse(WechatApiCredentials.validEndpoint(base, path))
        }
        assertFalse(WechatApiCredentials.validEndpoint("https://one.invalid/?key=test"))
        assertFalse(WechatApiCredentials.validEndpoint("https://user:pass@one.invalid"))
    }

    @Test fun aRejectedEndpointDoesNotOverwriteTheExistingKey() = runBlocking {
        credentials.save("a", "https://one.invalid", "alpha")
        assertTrue(runCatching { credentials.save("a", "bad\\nurl", "new") }.isFailure)
        assertEquals("alpha", credentials.load("a", "https://one.invalid"))
    }
}

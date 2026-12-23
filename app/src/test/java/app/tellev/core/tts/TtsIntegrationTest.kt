package app.tellev.core.tts

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.security.SecretStore
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TtsIntegrationTest {
    @get:Rule val dir = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val secrets = object : SecretStore {
        val data = mutableMapOf<String, String>()
        @Volatile var fail = false
        override suspend fun readSecret(id: String): String? {
            if (fail) throw IOException("locked")
            return data[id]
        }
        override suspend fun putSecret(id: String, value: String) { data[id] = value }
        override suspend fun deleteSecret(id: String) { data.remove(id) }
        override suspend fun listSecretIds() = data.keys.toList()
    }
    private val ext by lazy { ExtensionSettingsStore(dir.newFolder().toPath()) }
    private val store by lazy { TtsSettingsStore(ext, secrets) }
    private val original = TtsSettings(
        enabled = true,
        local = TtsProviderConn(
            baseUrl = "https://first.test", apiKey = "example-first",
            connected = true, connectedBaseUrl = "https://first.test", voices = listOf("demo.wav"),
        ),
        voxcpm2 = TtsProviderConn(baseUrl = "https://second.test", apiKey = "example-second"),
    )

    @After fun close() { scope.cancel() }

    private fun runtime(respond: (Request) -> String): TtsRuntime {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().protocol(Protocol.HTTP_1_1).request(request).code(200).message("OK")
                .body(respond(request).toResponseBody()).build()
        }.build()
        return TtsRuntime(store, IndexTtsClient(client), TtsCache(dir.newFolder()), scope)
    }

    private suspend fun TtsRuntime.loaded() = withTimeout(5000) {
        persistence.first { it != TtsPersistence.LOADING }
    }

    @Test fun credentialsStayLocalAndCannotFollowARestoredEndpoint() = runBlocking {
        store.save(original)
        assertEquals(original, store.load())
        assertFalse(Json.encodeToString(original).contains("example-"))
        val portable = ext.getSettings(TtsSettingsStore.EXTENSION_ID).toString()
        assertFalse(portable.contains("apiKey"))
        assertFalse(portable.contains("example-"))
        val replaced = portable.replace("first.test", "new.test")
        ext.saveSettings(TtsSettingsStore.EXTENSION_ID, Json.parseToJsonElement(replaced).jsonObject)
        val loaded = store.load()
        assertEquals("", loaded.local.apiKey)
        assertFalse(loaded.isReady())
        assertEquals("example-second", loaded.voxcpm2.apiKey)
    }

    @Test fun failedReadKeepsStoredSettingsAndCanRetry() = runBlocking {
        store.save(original)
        secrets.fail = true
        val runtime = runtime { error("Unexpected network") }
        assertEquals(TtsPersistence.READ_ERROR, runtime.loaded())
        runtime.update { it.copy(enabled = false) }
        secrets.fail = false
        runtime.retrySettings()
        assertEquals(TtsPersistence.READY, runtime.loaded())
        assertEquals(original, runtime.settings.value)
        assertEquals(original, store.load())
    }

    @Test fun responseFromPreviousProfileCannotSwitchProviderBack() = runBlocking {
        store.save(original)
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val runtime = runtime {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            """{"voices":["obsolete.wav"]}"""
        }
        assertEquals(TtsPersistence.READY, runtime.loaded())
        val pending = async { runtime.connect() }
        withTimeout(5000) { started.await() }
        runtime.update { it.copy(provider = TTS_PROVIDER_VOXCPM2) }
        release.countDown()
        assertTrue(pending.await() is TtsConnectResult.Failure)
        assertEquals(TTS_PROVIDER_VOXCPM2, runtime.settings.value.provider)
        assertEquals(original.local, runtime.settings.value.local)
        assertEquals(original.voxcpm2, runtime.settings.value.voxcpm2)
    }

    @Test fun connectionReportsWriteFailureAndRetryPersistsLatestChanges() = runBlocking {
        store.save(original)
        val runtime = runtime { """{"voices":["new.wav"]}""" }
        assertEquals(TtsPersistence.READY, runtime.loaded())
        secrets.fail = true
        assertTrue(runtime.connect() is TtsConnectResult.Failure)
        assertEquals(TtsPersistence.SAVE_ERROR, runtime.persistence.value)
        secrets.fail = false
        runtime.retrySettings()
        withTimeout(5000) { runtime.persistence.first { it == TtsPersistence.READY } }
        assertEquals(listOf("new.wav"), store.load().local.voices)
    }

    @Test fun synthesisAndCacheAreIsolatedByEndpoint() = runBlocking {
        store.save(original)
        val requests = AtomicInteger()
        val runtime = runtime { request ->
            if (request.url.encodedPath == "/v1/audio/voices") {
                """{"voices":["demo.wav"]}"""
            } else {
                requests.incrementAndGet()
                request.url.host
            }
        }
        assertEquals(TtsPersistence.READY, runtime.loaded())
        repeat(2) { assertEquals("first.test", runtime.synthesize("demo.wav", "Hello").readText()) }
        assertEquals(1, requests.get())
        runtime.update { it.withConn { conn -> conn.copy(baseUrl = "https://another.test") } }
        assertEquals("", runtime.settings.value.conn().apiKey)
        assertFalse(runtime.settings.value.isReady())
        assertTrue(runtime.connect() is TtsConnectResult.Success)
        assertEquals("another.test", runtime.synthesize("demo.wav", "Hello").readText())
        assertEquals(2, requests.get())
    }

    @Test fun contactCacheNamesCannotEscapeOrAlias() {
        val cache = TtsCache(dir.newFolder())
        val global = cache.store("local", "a", 0.0, "test", byteArrayOf(1))
        val other = cache.storeContact("a-b", "local", "a", 0.0, "test", byteArrayOf(2))
        val nested = cache.storeContact("a/b", "local", "a", 0.0, "test", byteArrayOf(3))
        val similar = cache.storeContact("a_b", "local", "a", 0.0, "test", byteArrayOf(4))
        cache.clearContact("..")
        cache.clearContact(".")
        cache.clearContact("a/b")
        assertFalse(nested.exists())
        assertTrue(global.isFile && other.isFile && similar.isFile)
    }
}

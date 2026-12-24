package app.tellev.core.plugin

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.tts.*
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoundEightSpeechTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun externalSpeechPreferencesAreDurableVersionedAndDoNotExposeKeys() = runBlocking {
        val f = ParityFixture(temp)
        val store = TtsSettingsStore(ExtensionSettingsStore(temp.newFolder().toPath()), ModuleSecrets())
        store.save(TtsSettings(enabled = true, local = TtsProviderConn(baseUrl = "https://s.invalid", apiKey = "held-key")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val runtime = TtsRuntime(store, IndexTtsClient(OkHttpClient()), TtsCache(temp.newFolder()), scope, f.hub)
            f.hub.windows.speech = { _, p -> runtime.preferences(p) }
            f.start()
            f.install()
            withTimeout(5000) { runtime.persistence.first { it != TtsPersistence.LOADING } }
            suspend fun rpc(text: String) = f.call(Services.HOST_AUDIO, text)
            val current = rpc("""{"action":"settings.read"}""")
            assertFalse("held-key" in current.toString())
            val rev = current.string("revision")
            val command = """{"action":"settings.update","revision":"$rev",
                "patch":{"emotion":0.3,"previewText":"Testing","favoriteVoices":["a","b"]}}"""
            val saved = rpc(command)
            assertEquals(listOf("a", "b"), store.load().favoriteVoices)
            assertEquals("held-key", store.load().local.apiKey)
            assertFalse("held-key" in saved.toString())
            denied("CONFLICT") { rpc(command) }
            val move = """{"action":"settings.update","revision":"${saved.string("revision")}",
                "patch":{"endpoint":"https://other.invalid"}}"""
            f.grants.revoke(f.actor, SECRETS_MANAGE)
            denied("PERMISSION_DENIED") { rpc(move) }
            f.grants.grantAll(f.actor, setOf(SECRETS_MANAGE))
            rpc(move)
            assertEquals("", store.load().local.apiKey)
            assertFalse(store.load().isReady())
        } finally {
            scope.cancel()
        }
    }

    @Test fun externalVoiceUsesQueueCacheAndRealGrantsWithoutReceivingConnectionSecrets() = runBlocking {
        val f = ParityFixture(temp)
        f.start()
        f.install()
        val id = "community.test-speech"
        val dir = temp.newFolder()
        // Two zero bytes after a PCM container header. No model or audio device involved.
        val fixture = "UklGRiYAAABXQVZFZm10IBAAAAABAAEAQB8AAIA+AAACABAAZGF0YQIAAAAAAA=="
        dir.resolve("manifest.json").writeText("""
            {"id":"$id","name":"Speech","version":"1.0.0","main":"main.js",
             "provides":["audio.tts"],"permissions":["storage","service.call","media","service.replace"]}
        """.trimIndent())
        dir.resolve("main.js").writeText("""
          module.exports = {activate(ctx) {
            let called = false;
            ctx.provide("audio.tts", p => {
                if (p.apiKey || p.baseUrl || JSON.stringify(p).includes("secret-marker")) throw Error("unexpected data");
                if (p.action === "voices") return {voices:["local-1"]};
                if (p.action !== "synthesize" || p.voice !== "local-1" || p.text !== "hello" || called) throw Error("unexpected request");
                called = true;
                return {base64:"$fixture"};
            });
          }};
        """.trimIndent())
        val installed = f.manager.installDirectory(dir.toPath())
        f.grants.grantAll(id, installed.manifest.permissions)
        f.manager.setPluginEnabled(id, true)
        f.hub.profileStore.setGlobalConnection(Services.AUDIO_TTS, id)
        val context = PluginCallContext(f.actor, Services.HOST_AUDIO)
        val store = TtsSettingsStore(ExtensionSettingsStore(temp.newFolder().toPath()), ModuleSecrets())
        store.save(TtsSettings(enabled = true, local = TtsProviderConn(baseUrl = "https://example.invalid", apiKey = "secret-marker")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = OkHttpClient.Builder().addInterceptor { error("unexpected native HTTP") }.build()
            val runtime = TtsRuntime(store, IndexTtsClient(client), TtsCache(temp.newFolder()), scope, f.hub)
            withTimeout(5000) { runtime.persistence.first { it != TtsPersistence.LOADING } }
            f.grants.revoke(f.actor, NETWORK)
            assertEquals(listOf("local-1"), runtime.listVoices(context))
            assertTrue(runtime.connect(context) is TtsConnectResult.Success)
            suspend fun request() = runtime.synthesizeInteractive("k", "local-1", "hello", context = context)
            assertArrayEquals(Base64.getDecoder().decode(fixture), request().readBytes())
            assertTrue(runtime.isCached("local-1", "hello", context = context))
            assertArrayEquals(Base64.getDecoder().decode(fixture), request().readBytes())
            f.grants.revoke(id, MEDIA)
            assertFalse(runtime.isCached("local-1", "hello", context = context))
            assertEquals(TtsErrorKind.NOT_CONNECTED, (runCatching { request() }.exceptionOrNull() as TtsException).kind)
        } finally {
            scope.cancel()
        }
    }
}

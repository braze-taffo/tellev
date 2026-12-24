package app.tellev.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.tellev.TellevGraph
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.phoneFor
import app.tellev.core.wechat.*
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.WechatViewModelFactory
import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*

/** Run the same commands as the Compose buttons with a real application graph and installed JS. */
internal suspend fun exercisePhoneCommands(graph: TellevGraph, session: ChatSession, cache: File) {
    val hub = graph.pluginHub
    val manager = graph.pluginManager
    val phone = "tellev.wechat"
    val provider = "fixture.phone-commands"
    val id = session.id
    val services = listOf(Services.WECHAT_WALLET, Services.WECHAT_CHAT, Services.WECHAT_PROXY, Services.WECHAT_RELATIONSHIP, Services.LLM_GENERATE)
    val previous = hub.profileStore.activeProfile().consumerConnections[phone].orEmpty()
    val builtInChat = checkNotNull(hub.resolveProviderId(Services.WECHAT_CHAT, phone))
    val builtInWallet = checkNotNull(hub.resolveProviderId(Services.WECHAT_WALLET, phone))
    val networkWasGranted = hub.permissionStore.isGranted(builtInChat, PluginPermission.NETWORK)
    val storageWasGranted = hub.permissionStore.isGranted(builtInWallet, PluginPermission.STORAGE)
    val source = File(cache, id).apply { check(mkdir()) }
    val owner = ViewModelStore()
    var installed = false
    suspend fun until(label: String, check: suspend () -> Boolean) {
        val reached = withTimeoutOrNull(8_000) {
            while (!check()) delay(35)
            true
        }
        assertEquals(label, true, reached)
    }
    try {
        graph.wechatStore.patch(id) { it.copy(
            nowMillis = 1770000000000L, clockMigrated = true, wallet = WxWallet(openingCents = 250),
            contacts = listOf(WxContact("friend", "灯影")), chats = listOf(
                WxChat("dialog", WX_CHAT_SINGLE, "friend", messages = listOf(
                    WxMessage("first", WX_ME, text = "你好", createdAtMillis = 1769999999000L),
                )),
            ),
        ) }
        val page = withContext(Dispatchers.Main) {
            val factory = WechatViewModelFactory(
                graph.dataStore, graph.phoneFor(PluginCallContext(phone, Services.WECHAT_UI)),
                graph.wechatSettingsStore, graph.wechatStore, graph.secretStore, enabled = graph.wechatEnabledFlow,
                may = { hub.permissionStore.isGranted(phone, it) },
            )
            ViewModelProvider(owner, factory)[WechatViewModel::class.java].also {
                it.bindTo(session, mirror = true)
            }
        }
        suspend fun edit(amount: String) = withContext(Dispatchers.Main) {
            page.editWallet(WechatViewModel.WalletField.BALANCE, amount)
        }
        suspend fun balance(cents: Long) {
            until("Saved and displayed balance must both become $cents") {
                page.data.value.wallet?.openingCents == cents && graph.wechatStore.read(id).wallet?.openingCents == cents
            }
        }
        balance(250)
        edit("3.00")
        balance(300)
        source.resolve("manifest.json").writeText("""
            {"id":"$provider","name":"Commands","version":"1.0.0","main":"main.js",
             "permissions":["storage","wechat.read","wechat.write","service.replace","service.call","chat.read",
                "worldbook.read","character.read","llm.invoke","network"],
             "provides":["social.wechat.wallet","social.wechat.proxy","social.wechat.chat","social.wechat.relationship","llm.generate"],
             "serviceSpecs":[{"name":"llm.generate","streaming":true}]}
        """.trimIndent())
        source.resolve("main.js").writeText("""
            module.exports = {activate(ctx) {
              ctx.provideStream("llm.generate", async (p,emit,signal,call) => {
                if (call.callerPluginId !== "$phone" || call.sessionId !== "$id" || p.apiKey || p.baseUrl)
                  throw Error("Unexpected generation context");
                if (!call.callerChain.includes("$builtInChat")) throw Error("Lost delegated permission check");
                if (await ctx.storage.get("inference")) throw Error("Duplicate generation");
                await ctx.storage.set("inference",call.sessionId);
                emit({type:"done",done:true,text:"[文本]灯影: 收到了"});
              });
              for (const service of ctx.plugin.manifest.provides) {
                if (service === "llm.generate") continue;
                ctx.provide(service,async (p,c) => {
                  if (c.callerPluginId !== "$phone" || c.sessionId !== "$id" || p.sessionId !== c.sessionId) throw Error("Origin");
                  if (p.action === "edit") {
                    const old = await ctx.call("host.wechat",{action:"read"});
                    if (p.amount !== "7.00") throw Error("Unexpected amount");
                    await ctx.call("host.wechat",{action:"update",revision:old.revision,patch:{wallet:{openingCents:725}}});
                  }
                  await ctx.storage.set(p.action, service);
                  if (p.action === "reply") return await new Promise(() => {});
                  if (p.action === "send") return {ok:true,dropped:1,reasons:["BAD_AMOUNT"]};
                  return {ok:true};
                });
              }
            }};
        """.trimIndent())
        val plugin = manager.installDirectory(source.toPath(), autoEnable = false)
        installed = true
        hub.permissionStore.grantAll(provider, plugin.manifest.permissions)
        manager.setPluginEnabled(provider, true)
        services.forEach { hub.profileStore.setConsumerConnection(phone, it, provider) }
        edit("7.00")
        balance(725)
        fun hit(action: String, service: String) = hub.storageManager.get(provider, action) == JsonPrimitive(service)
        assertTrue(hit("edit", Services.WECHAT_WALLET))
        withContext(Dispatchers.Main) { page.generateReply("dialog") }
        until("JS reply pending") { hit("reply", Services.WECHAT_CHAT) && "dialog" in page.busyChats.value }
        withContext(Dispatchers.Main) { page.cancelReply("dialog") }
        until("stop reaches JS and clears pending state") { hit("stop", Services.WECHAT_CHAT) && page.busyChats.value.isEmpty() }
        withContext(Dispatchers.Main) {
            page.composeForMe("dialog", "报平安")
            page.refreshMoments()
            page.analyzeRelationship("friend")
        }
        until("proxy, moments and analysis handled") {
            hit("send", Services.WECHAT_PROXY) && hit("moments.refresh", Services.WECHAT_CHAT) &&
                hit("analyze", Services.WECHAT_RELATIONSHIP) && page.busyChats.value.isEmpty() &&
                !page.busyMoments.value && page.analyzingContactId.value == null && page.skippedNotice.value != null
        }
        assertNull(page.error.value)
        // Keep the external language model, but switch the command processor back.
        hub.profileStore.setConsumerConnection(phone, Services.WECHAT_CHAT, builtInChat)
        hub.permissionStore.revoke(builtInChat, PluginPermission.NETWORK)
        hub.permissionStore.revoke(provider, PluginPermission.NETWORK)
        assertEquals(provider, hub.resolveProviderId(Services.LLM_GENERATE, phone, requireStreaming = true))
        withContext(Dispatchers.Main) { page.generateReply("dialog") }
        until("official reply uses exactly one offline model call") { page.busyChats.value.isEmpty() }
        assertNull(page.error.value)
        assertEquals(JsonPrimitive(id), hub.storageManager.get(provider, "inference"))
        val messages = graph.wechatStore.read(id).chats.single().messages
        assertEquals(listOf("你好", "收到了"), messages.map { it.text })
        assertEquals(messages, page.data.value.chats.single().messages)
        hub.permissionStore.revoke(provider, PluginPermission.WECHAT_WRITE)
        edit("9.00")
        until("revocation is visible") { page.error.value != null }
        balance(725)
        hub.profileStore.setConsumerConnection(phone, Services.WECHAT_WALLET, previous[Services.WECHAT_WALLET])
        edit("8.00")
        balance(800)
        withContext(Dispatchers.Main) { page.consumeError() }
        hub.permissionStore.revoke(builtInWallet, PluginPermission.STORAGE)
        edit("11.00")
        until("the built-in wallet also loses write access") { page.error.value != null }
        balance(800)
    } finally {
        withContext(Dispatchers.Main) { owner.clear() }
        if (networkWasGranted) hub.permissionStore.grant(builtInChat, PluginPermission.NETWORK)
        if (storageWasGranted) hub.permissionStore.grant(builtInWallet, PluginPermission.STORAGE)
        services.forEach { hub.profileStore.setConsumerConnection(phone, it, previous[it]) }
        if (installed) manager.uninstallPlugin(provider, false)
        source.resolve("manifest.json").delete()
        source.resolve("main.js").delete()
        source.delete()
    }
}

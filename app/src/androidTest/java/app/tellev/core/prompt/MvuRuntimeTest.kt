package app.tellev.core.prompt

import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.TellevGraph
import app.tellev.core.extension.*
import app.tellev.core.storage.CharacterImporter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MvuRuntimeTest {
    @org.junit.Before fun launchForegroundActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.startActivitySync(android.content.Intent(instrumentation.targetContext, app.tellev.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.waitForIdleSync()
    }

    @Test fun daoYuanRunsActualMvuAndZodInAndroidWebView() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val raw = instrumentation.context.assets.open("dao.json").bufferedReader().use { it.readText() }
        checkMvu(raw)
    }

    /** Public, offline card exercising the packaged MVU and Zod modules through the plugin router. */
    @Test fun bundledMvuAppliesPatchToNewReplyOnly() = runBlocking {
        checkMvu("""
            {
              "spec":"chara_card_v2","spec_version":"2.0","data":{
                "name":"MVU test","first_mes":"开始",
                "character_book":{"name":"Variables","entries":[
                  {"id":1,"keys":[],"comment":"[initvar] Initial data","enabled":false,
                   "content":"主角:\n  生命: 100","insertion_order":1}
                ]},
                "extensions":{"tavern_helper":{"scripts":[
                  {"type":"script","id":"mvu","name":"MVU","enabled":true,
                   "content":"import 'https://cdn.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate/artifact/bundle.js';"},
                  {"type":"script","id":"schema","name":"Schema","enabled":true,
                   "content":"import { registerMvuSchema } from 'https://cdn.jsdelivr.net/gh/StageDog/tavern_resource/dist/util/mvu_zod.js'; registerMvuSchema(z.object({主角: z.object({生命: z.coerce.number()})}));"}
                ]}}
              }
            }
        """.trimIndent())
    }

    private suspend fun checkMvu(raw: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val card = CharacterImporter().importFromJson(raw)
        val graph = TellevGraph.create(instrumentation.targetContext)
        check(instrumentation.targetContext.packageName.endsWith(".mvuvalidation"))
        val host = graph.awaitScriptHost()
        val runtime = checkNotNull(host.webViewRuntime())
        val data = Json.parseToJsonElement(raw).jsonObject["data"]!!.jsonObject
        val bookId = "dao-" + java.util.UUID.randomUUID()
        val book = requireNotNull(card.characterBook).copy(id = bookId, name = bookId)
        val scopes = mutableMapOf<String, JsonObject>()
        val chat = mutableListOf(buildJsonObject {
            put("name", card.name); put("mes", card.firstMessage); put("swipe_id",0)
            put("is_user",false); put("is_system",false)
            put("swipes",buildJsonArray { add(card.firstMessage) }); put("variables",JsonArray(emptyList()))
        })
        val lock = Any()
        host.setContextProvider(object : ExtensionContextProvider {
            override suspend fun compatibilityStorage(operation: String, payload: JsonObject) = synchronized(lock) {
                when (operation) {
                    "getCharWorldbookNames" -> buildJsonObject {
                        put("primary", bookId)
                        put("additional", JsonArray(emptyList()))
                    }
                    "getVariables" -> buildJsonObject {
                        put("variables", scopes[payload.getValue("type").jsonPrimitive.content] ?: JsonObject(emptyMap()))
                    }
                    "replaceVariables" -> {
                        scopes[payload.getValue("type").jsonPrimitive.content] = payload.getValue("variables").jsonObject
                        buildJsonObject { put("ok", true) }
                    }
                    else -> error("Unexpected storage operation: $operation")
                }
            }

            override fun snapshot() = synchronized(lock) { buildJsonObject {
                put("chat", JsonArray(chat.toList())); put("chatId","instrumentation"); put("name2",card.name)
                put("characterWorldBooks",buildJsonArray { add(bookId) }); put("globalWorldBooks",JsonArray(emptyList()))
                put("worldBooks",buildJsonArray { add(buildJsonObject {
                    put("name",bookId); put("entries",data["character_book"]!!.jsonObject["entries"]!!)
                }) })
            } }
            override suspend fun setChatMessages(messages: JsonArray, options: JsonObject): Boolean = synchronized(lock) {
                messages.forEach { element ->
                    val m=element.jsonObject; val index=m["message_id"]!!.jsonPrimitive.int
                    val old=chat[index]
                    chat[index]=buildJsonObject {
                        old.forEach { (k,v)->put(k,v) }
                        m["message"]?.let { put("mes",it) }
                        m["swipes_data"]?.let { put("variables",it) }
                        m["data"]?.let { put("variables", JsonArray(listOf(it))) }
                    }
                }; true
            }
        })
        host.setMessageVariableBackend(object : MessageVariableBackend {
            override fun messageCount() = synchronized(lock) { chat.size }
            override fun messageVariables(index: Int) = synchronized(lock) {
                chat[index]["variables"]?.jsonArray?.getOrNull(0) as? JsonObject
            }
            override fun lastIndexWithVariables() = synchronized(lock) {
                chat.indexOfLast { !it["variables"]!!.jsonArray.isEmpty() }
            }
            override fun replaceMessageVariables(index: Int, variables: JsonObject) = synchronized(lock) {
                chat[index]=JsonObject(chat[index] + ("variables" to JsonArray(listOf(variables))))
            }
        })
        val id="mvu-instrumentation"
        graph.permissionManager.grantPermission(id,ExtensionPermission.Storage)
        // The compact worldbook API reads the store, independently of the context snapshot.
        graph.dataStore.saveWorldBook(book)
        try {
            val handle = host.load(ExtensionManifest(id = id, permissions = setOf(ExtensionPermission.Storage),
                characterScript = true, version = "character-card"),
                CharacterTavernHelperScripts.buildIsolatedScriptSource(card))
            assertTrue(handle.loaded)
            assertTrue(handle.scriptFailures.toString(), handle.scriptFailures.isEmpty())
            val initial=runtime.evaluateRuntime(id,"getVariables({type:'message',message_id:0}).stat_data.主角.生命")
            assertEquals("100", initial)
            synchronized(lock) { chat.add(buildJsonObject {
                put("name",card.name);put("is_user",false);put("swipe_id",0)
                put("variables",JsonArray(emptyList()));put("swipes",JsonArray(emptyList()))
                put("mes","测试回复。<UpdateVariable><JSONPatch>[{\"op\":\"delta\",\"path\":\"/主角/生命\",\"value\":-15}]</JSONPatch></UpdateVariable>")
            }) }
            host.emit(ExtensionEvent("message_received",payload=buildJsonObject {
                put("args",buildJsonArray { add(1);add("normal") })
            }))
            assertEquals("85",runtime.evaluateRuntime(id,"getVariables({type:'message',message_id:1}).stat_data.主角.生命"))
            assertEquals("100",runtime.evaluateRuntime(id,"getVariables({type:'message',message_id:0}).stat_data.主角.生命"))
        } finally {
            try { host.unload(id) } finally { graph.dataStore.deleteWorldBook(bookId) }
        }
    }
}

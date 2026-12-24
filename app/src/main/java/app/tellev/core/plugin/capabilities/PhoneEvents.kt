package app.tellev.core.plugin.capabilities

import app.tellev.TellevGraph
import app.tellev.core.model.WorldBook
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.wechat.*
import kotlinx.serialization.json.*

/** Only identifiers are broadcast. The active reader rechecks grants and session on each read. */
internal fun PluginHub.postPhoneCommit(id: String, old: WechatData, data: WechatData) {
    val payload = buildJsonObject { put("sessionId", id) }
    postHostEvents(buildList {
        add(hostEvent(Events.WECHAT_CHANGED, payload, id))
        if (old.wallet != data.wallet || (old.chats != data.chats &&
                WechatWalletOps.balanceCents(old) != WechatWalletOps.balanceCents(data))
        ) add(hostEvent(Events.WECHAT_WALLET_CHANGED, payload, id))
        if (old.relationships != data.relationships || old.relLogs != data.relLogs) {
            add(hostEvent(Events.WECHAT_RELATIONSHIP_CHANGED, payload, id))
        }
        if (old.pendingVideoCall != data.pendingVideoCall || old.videoCalls != data.videoCalls) {
            add(hostEvent(Events.WECHAT_CALL_CHANGED, buildJsonObject {
                put("sessionId", id)
                put("pending", data.pendingVideoCall != null)
                put("records", data.videoCalls.size)
            }, id))
        }
        if (old.savedAvatars != data.savedAvatars || old.userInfo.avatarPath != data.userInfo.avatarPath ||
            (old.contacts != data.contacts && WechatMediaLibrary.collectAvatars(old) != WechatMediaLibrary.collectAvatars(data)) ||
            ((old.moments != data.moments || old.chats != data.chats || old.videoCalls != data.videoCalls) &&
                WechatMediaLibrary.collectSession(old) != WechatMediaLibrary.collectSession(data))
        ) add(hostEvent(Events.MEDIA_LIBRARY_CHANGED, buildJsonObject { put("source", "phone") }, null))
    })
}

internal suspend fun TellevGraph.storyBooksFor(id: String, books: List<WorldBook>): List<WorldBook> {
    val provider = selectedPhone(pluginHub) ?: return emptyList()
    if (!wechatEnabledFlow.value || !canShareWechatStory(pluginHub)) return emptyList()
    val service = Services.WECHAT_STORY
    if (pluginHub.resolveProviderId(service, provider) == null) return emptyList()
    val response = try {
        pluginHub.call(provider, service, buildJsonObject {
            put("sessionId", id)
            put("imageRules", WechatStoryBridge.booksHaveImageRules(books))
        }, id) as? JsonObject
    } catch (_: PluginException) {
        return emptyList() // An unavailable optional phone must not block the story.
    }
    val book = response?.get("book") as? JsonObject ?: return emptyList()
    return try {
        listOf(book.checkedInput().readAs<WorldBook>().copy(id = WechatStoryBridge.STORY_BOOK_ID))
    } catch (_: IllegalArgumentException) {
        emptyList()
    } catch (_: PluginException) {
        emptyList()
    }
}

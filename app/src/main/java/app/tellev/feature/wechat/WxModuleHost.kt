package app.tellev.feature.wechat

import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatSettingsStore
import app.tellev.core.wechat.WechatStoryBridge
import app.tellev.core.wechat.WechatStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * 微信扩展模块（地图 / 附近的人 / 打招呼 / 同城动态）的宿主接口（设计纪要 §18.2）。
 * [WechatViewModel] 实现它；模块类只拿这个接口 + 自己的模块文件，不直接改 ViewModel /
 * Comms / Models——契约的共享文件归属表的落地。AI 调用走 [WechatComms.runModuleGeneration]。
 * 注意：仅限本模块使用（app 单 Gradle 模块内可见），不要当公开 API。
 */
interface WxModuleHost {
    /** viewModelScope：模块内协程一律 launch 在这里。 */
    val scope: CoroutineScope

    /** 存档即真相：屏幕 / 模块只 collect。 */
    val data: StateFlow<WechatData>

    /** 当前绑定的正文会话 id；null = 未绑定。 */
    val sessionId: StateFlow<String?>

    val comms: WechatComms
    val store: WechatStore
    val settingsStore: WechatSettingsStore

    /** 读角色卡 / 世界书条目 / 正文会话用。 */
    val dataStore: StDataStore

    /** 正文桥（档案 / 位置注入回正文）；null = 未接线。 */
    val storyBridge: WechatStoryBridge?

    /** 读改写存档并回写 [data]；false = 存档不可读（模块自行 reportError 或忽略）。 */
    suspend fun updatePhone(transform: (WechatData) -> WechatData): Boolean

    /**
     * 重读存档并回写 [data]（2026-12-25 五期提炼自正式聊天 runReply 的收尾）：
     * 临时会话轮结束（成功 / 失败 / 取消）与配图落地后调用，页面数据即时刷新——
     * 否则落库的新消息要退出重进才出现。
     */
    suspend fun refreshPhoneData(sessionId: String?)

    /** 全局横幅报错（空串 / null 忽略）。 */
    fun reportError(message: String?)

    /**
     * 附近的人刷新有变化时的横幅预览文本（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.7）。
     * 宿主转成全局通知（同 key 合并）；空串 = 本轮无变化，不发。默认空实现保证独立编译。
     */
    fun notifyNearbyRefreshed(preview: String) {}

    // ---- 共享回复轮（临时会话复用正式聊天的忙态 / 计时 / 停止）----

    /**
     * 开始一轮回复：同一聊天已在生成时返回 null（调用方直接放弃）。
     * 返回本轮开始时刻（[android.os.SystemClock.elapsedRealtime]），用于计时与定格耗时。
     */
    fun beginReplyRound(chatId: String): Long?

    /** 一轮结束：清忙态；[recordDuration] = true 时把总耗时记进定格耗时条。 */
    fun endReplyRound(chatId: String, startedAt: Long, recordDuration: Boolean)

    /** 登记在途 Job：窗口的「停止」经 [app.tellev.feature.wechat.WechatViewModel.cancelReply] 取消它。 */
    fun trackReplyJob(chatId: String, job: kotlinx.coroutines.Job)

    /** 本轮回复带出的话题卡（聊天窗口在输入框上方展示，点选填入草稿）。 */
    fun publishChatTopics(chatId: String, topics: List<String>)
}

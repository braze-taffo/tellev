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

    /** 全局横幅报错（空串 / null 忽略）。 */
    fun reportError(message: String?)
}

package app.tellev.core.wechat

/**
 * 微信扩展模块（地图 / 附近的人 / 打招呼 / 同城动态）的 AI 调用统一出口。
 * 实现挂在 [WechatComms.runModuleGeneration]：解析 provider 配置 + 一次非预设生成。
 * 模块侧一律走这个入口，不自己碰 `WechatComms` 的私有请求路径。
 */
data class WxModuleGeneration(
    val ok: Boolean,
    /** 模型原始输出文本（ok 时非空；模块自行解析）。 */
    val text: String = "",
    /** 失败原因（!ok 时非空，已本地化，可直接 reportError）。 */
    val error: String? = null,
)

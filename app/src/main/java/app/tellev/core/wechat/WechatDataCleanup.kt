package app.tellev.core.wechat

/**
 * 「清除本对话微信数据」的口径（2026-12-25 拍板）。微信的全部业务数据都装在一份
 * [WechatData] 文档里，所以「清空」= 把文档重置成初始值，只保留：
 *  - 「我」的身份 [WechatData.userInfo] 与它的拷贝来源 [WechatData.personaSourceId]
 *    （用户明确：我的身份不要清理）及身份不一致询问的「保持」快照
 *    [WechatData.personaMismatchDismissal]（跟身份走，清完不重复问）；
 *  - 本对话的微信设置 [WechatData.sessionSettings]（世界书勾选等，属于设置不是业务数据）；
 *  - 微信时钟 [WechatData.nowMillis] / [WechatData.storyTimeMillis] / [WechatData.clockMigrated]
 *    （时钟不是内容：清完手机立刻还能发消息，不用等下一次正文同步）。
 *
 * 故事里已有的 `<wechat>` 内容会在下一次正文同步时重新导入——与新建对话一致；
 * 清除动作本身不主动触发同步。
 *
 * 媒体文件不在文档里，由 [sessionMediaPaths] 从被清掉的字段里收集；正文媒体记录
 * （[WechatMediaLibrary.SRC_STORY]）属于正文，不在其中，绝不删。
 */
internal object WechatDataCleanup {

    /** 清除后的文档：身份、身份来源、本对话设置与时钟保留，其余全部回到默认值。 */
    fun cleared(data: WechatData): WechatData = WechatData(
        userInfo = data.userInfo,
        personaSourceId = data.personaSourceId,
        // 身份保留，对身份的「保持」选择一并保留，清完不会重新问同一件事。
        personaMismatchDismissal = data.personaMismatchDismissal,
        sessionSettings = data.sessionSettings,
        nowMillis = data.nowMillis,
        storyTimeMillis = data.storyTimeMillis,
        clockMigrated = data.clockMigrated,
    )

    /**
     * 属于本对话、会随清除一并变成孤儿的媒体文件（相对数据根）。
     * 不含「我」的头像（身份保留）与正文媒体记录（不在文档里）。
     */
    fun sessionMediaPaths(data: WechatData): Set<String> = filePaths(data, includeMeAvatar = false)

    /** 文档引用的全部媒体文件（含「我」的头像）；删除前对其他会话做引用检查用。 */
    fun allMediaPaths(data: WechatData): Set<String> = filePaths(data, includeMeAvatar = true)

    /**
     * 从数据根 [root] 物理删除 [data] 引用的本对话媒体文件，返回删掉的个数。
     *
     * - [protectedPaths]：正文媒体记录的文件，绝不删（正文的图片不属于微信）；
     * - [otherDocumentTexts]：其他会话文档的原文，出现该路径就说明还有人在用，跳过
     *   （用原文而不是解析后的模型，坏档也能检查）；
     * - 只删数据根内的相对路径，越界的一律跳过。
     */
    fun deleteMediaFiles(
        root: java.io.File,
        data: WechatData,
        protectedPaths: Set<String>,
        otherDocumentTexts: List<String>,
    ): Int {
        val rootPath = root.absolutePath + java.io.File.separator
        var deleted = 0
        for (path in sessionMediaPaths(data)) {
            if (path in protectedPaths) continue
            if (otherDocumentTexts.any { it.contains(path) }) continue
            val file = java.io.File(root, path)
            if (!file.absolutePath.startsWith(rootPath)) continue
            if (runCatching { file.delete() }.getOrDefault(false)) deleted++
        }
        return deleted
    }

    private fun filePaths(data: WechatData, includeMeAvatar: Boolean): Set<String> {
        val out = LinkedHashSet<String>()
        fun add(path: String?) {
            clean(path)?.let(out::add)
        }

        if (includeMeAvatar) add(data.userInfo.avatarPath)

        for (contact in data.contacts) {
            add(contact.avatarPath)
            add(contact.avatarOriginalPath)
            add(contact.callBackgroundPath)
        }
        for (chat in data.chats) {
            for (message in chat.messages) {
                add(message.mediaPath)
                add(message.posterPath)
            }
        }
        for (call in data.videoCalls) {
            call.framePaths.forEach(::add)
            call.xrayFramePaths.forEach(::add)
            add(call.lastFramePath)
        }
        for (post in data.moments) addPostMedia(post, ::add)
        for (person in data.nearbyPeople) {
            add(person.avatarPath)
            add(person.avatarOriginalPath)
            for (post in person.moments) addPostMedia(post, ::add)
        }
        for (post in data.localFeed?.posts.orEmpty()) {
            add(post.imagePath)
            add(post.posterPath)
        }
        return out
    }

    private fun addPostMedia(post: WxMomentPost, add: (String?) -> Unit) {
        for (image in post.images) {
            add(image.path)
            add(image.posterPath)
        }
    }

    /**
     * 只接受数据根下的相对路径：内置头像（`builtin:`）、绝对路径、盘符路径与带 `..`
     * 的路径一律丢弃——媒体路径都是程序生成的正规相对路径，越界的宁可不删。
     */
    private fun clean(path: String?): String? {
        val value = path?.trim().orEmpty()
        if (value.isBlank() || value.startsWith("builtin:")) return null
        val normalized = value.replace('\\', '/')
        if (normalized.startsWith("/") || normalized.split('/').any { it == ".." }) return null
        if (normalized.length >= 2 && normalized[1] == ':') return null
        return normalized
    }
}
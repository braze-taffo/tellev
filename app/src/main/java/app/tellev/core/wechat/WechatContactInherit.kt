package app.tellev.core.wechat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「AI 生成联系人」的会话继承：新开正文会话时可以把同一角色卡上一会话生成过的联系人
 * 连同头像直接搬过来，不再调接口。只搬联系人资料与头像文件——聊天记录、攻略分析等
 * 仍是各会话自己的，不跟着走。
 */
object WechatContactInherit {

    /** 上一会话的联系人并入当前通讯录：同 id 的以上一会话版本为准，其余保留。 */
    fun mergeInto(current: List<WxContact>, inherited: List<WxContact>): List<WxContact> {
        val ids = inherited.map { it.id }.toSet()
        return current.filter { it.id !in ids } + inherited
    }

    /**
     * 给继承来的头像另立副本：头像/原图在数据根下各复制一份新文件（沿用 av-* / avai-*
     * 命名，联系人 id 散列 + 新时间戳），联系人改记新路径。必须复制而不是共用——重新
     * 生成头像会删旧文件，两会话共用一个文件会让另一边的头像凭空消失。源文件不在或
     * 复制失败就把对应路径置空（ initials 兜底展示），绝不留下指向别会话文件的路。
     */
    suspend fun copyAvatarFiles(root: File, contacts: List<WxContact>): List<WxContact> =
        withContext(Dispatchers.IO) {
            contacts.map { contact ->
                if (contact.avatarPath.isBlank() && contact.avatarOriginalPath.isBlank()) return@map contact
                val stamp = java.util.UUID.randomUUID()
                val tag = contact.id.hashCode().toUInt().toString(16).take(8).padStart(8, '0')
                fun copied(sourceRel: String, name: String): String {
                    if (sourceRel.isBlank()) return ""
                    val source = WechatMediaFiles.resolve(root, sourceRel) ?: return ""
                    if (!source.isFile) return ""
                    val rel = "user/avatars/$name"
                    File(root, "user/avatars").mkdirs()
                    val ok = runCatching { source.copyTo(File(root, rel), overwrite = false).isFile }
                        .getOrDefault(false)
                    return if (ok) rel else ""
                }
                val avatar = copied(contact.avatarPath, "av-$tag-$stamp.png")
                val original = copied(contact.avatarOriginalPath, "avai-$tag-$stamp.png")
                if (avatar == contact.avatarPath && original == contact.avatarOriginalPath) {
                    contact
                } else {
                    contact.copy(avatarPath = avatar, avatarOriginalPath = original)
                }
            }
        }
}

package app.tellev.core.wechat

import java.io.File
import java.nio.file.Files

/** Only direct children produced by the media runner and the avatar editor belong to the phone. */
internal object WechatMediaFiles {
    private val name = Regex("""user/(?:avatars/av(?:ai)?-|images/mag-)[\p{L}\p{N}_.-]+\.[a-zA-Z0-9]{1,8}""")

    fun owned(relative: String): Boolean = name.matches(relative)

    fun resolve(root: File, relative: String): File? {
        if (!owned(relative)) return null
        val expected = File(root.canonicalFile, relative)
        return expected.takeIf { it.canonicalFile == it && !Files.isSymbolicLink(it.toPath()) }
    }

    fun extension(value: String): String = value.lowercase()
        .takeIf { it in setOf("jpeg", "jpg", "png", "webp", "gif", "bmp", "avif", "heic", "heif") }
        ?: "png"
}

package app.tellev.core.extension

import android.content.Context
import android.webkit.WebResourceResponse

/** Exact URL aliases only: arbitrary card resources continue to use their own URL. */
object CompatAssets {
    private val iconAssets = listOf("icons.css", "fa-solid-900.woff2", "fa-regular-400.woff2", "fa-brands-400.woff2")
        .associateBy { "https://extensions.tellev.local/fontawesome/$it" }

    private val aliases = buildMap {
        put("https://extensions.tellev.local/compat/globals.js", "globals.js")
        put("https://extensions.tellev.local/compat/message-host.js", "message-host.js")
        put("https://extensions.tellev.local/compat/message.js", "message.js")
        put("https://extensions.tellev.local/compat/chat.js", "chat.js")
        for (host in listOf("testingcf.jsdelivr.net", "cdn.jsdelivr.net", "fastly.jsdelivr.net")) {
            put("https://$host/gh/MagicalAstrogy/MagVarUpdate/artifact/bundle.js", "mvu.js")
            put("https://$host/gh/StageDog/tavern_resource/dist/util/mvu_zod.js", "mvu-zod.js")
        }
    }

    internal fun isMvuResource(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        return aliases[path] in setOf("mvu.js", "mvu-zod.js")
    }

    fun intercept(context: Context, url: String, allowNativeMvu: Boolean = true): WebResourceResponse? {
        if (!allowNativeMvu && isMvuResource(url)) {
            // Returning null would let Chromium fetch the remote resource instead.
            return WebResourceResponse("application/javascript", "UTF-8", 403, "Disabled",
                mapOf("Cache-Control" to "no-store"), byteArrayOf().inputStream())
        }
        iconAssets[url]?.let { name ->
            val font = name.endsWith(".woff2")
            return WebResourceResponse(if (font) "font/woff2" else "text/css", if (font) null else "UTF-8",
                200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), context.assets.open("fontawesome/$name"))
        }
        val file = aliases[url] ?: return null
        return WebResourceResponse("application/javascript", "UTF-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache"),
            context.assets.open("compat/$file"))
    }

    fun source(context: Context, name: String): String =
        context.assets.open("compat/$name").bufferedReader().use { it.readText() }
}

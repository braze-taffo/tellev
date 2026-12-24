package app.tellev.core.tts

import java.io.File
import java.security.MessageDigest

/**
 * On-disk WAV cache (persists across restarts):
 *  - global scope (`global/<hash>.wav`): chat voice bubbles and video-call lines, content-addressed
 *    by provider + voice + emotion + cleaned text (the same semantic the server uses);
 *  - contact scope (`contacts/<contact>/<hash>.wav`): a contact's voice-settings preview, bound to
 *    that contact + provider + voice + emotion + preview text; cleared together with the contact.
 *
 * Same provider/voice/emotion/text always maps to the same key, so unchanged preview text reuses
 * the synthesized clip instead of calling the server again — and switching providers never
 * serves the other engine's audio.
 */
class TtsCache(rootDir: File) {
    private val globalDir = File(rootDir, "global")
    private val contactsDir = File(rootDir, "contacts")

    fun lookup(
        provider: String,
        voice: String,
        emotion: Double,
        text: String,
        cfgValue: Double? = null,
        timesteps: Int? = null,
    ): File? = existing(File(globalDir, cacheKey(provider, voice, emotion, text, cfgValue, timesteps)))

    fun store(
        provider: String,
        voice: String,
        emotion: Double,
        text: String,
        bytes: ByteArray,
        cfgValue: Double? = null,
        timesteps: Int? = null,
    ): File = write(
        File(globalDir, cacheKey(provider, voice, emotion, text, cfgValue, timesteps)),
        bytes,
        MAX_GLOBAL_FILES,
    )

    fun lookupContact(
        contactId: String,
        provider: String,
        voice: String,
        emotion: Double,
        text: String,
        cfgValue: Double? = null,
        timesteps: Int? = null,
    ): File? = existing(File(contactDir(contactId), cacheKey(provider, voice, emotion, text, cfgValue, timesteps)))

    fun storeContact(
        contactId: String,
        provider: String,
        voice: String,
        emotion: Double,
        text: String,
        bytes: ByteArray,
        cfgValue: Double? = null,
        timesteps: Int? = null,
    ): File = write(
        File(contactDir(contactId), cacheKey(provider, voice, emotion, text, cfgValue, timesteps)),
        bytes,
        MAX_CONTACT_FILES,
    )

    fun clearContact(contactId: String) {
        val dir = contactDir(contactId)
        runCatching { dir.deleteRecursively() }
    }

    fun clearAll() {
        runCatching { globalDir.deleteRecursively() }
        runCatching { contactsDir.deleteRecursively() }
    }

    private fun existing(file: File): File? = file.takeIf { it.isFile }

    @Synchronized
    private fun write(dest: File, bytes: ByteArray, maxFiles: Int): File {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(dest)) {
            runCatching { dest.delete() }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
        prune(dest.parentFile, maxFiles)
        return dest
    }

    /** Keep the newest [maxFiles] clips in [dir]; audio is regenerable cache data. */
    private fun prune(dir: File?, maxFiles: Int) {
        val files = dir?.listFiles { file -> file.isFile && file.name.endsWith(".wav") } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }

    private fun contactDir(contactId: String): File =
        File(contactsDir, "id-" + MessageDigest.getInstance("SHA-256")
            .digest(contactId.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) })

    companion object {
        private const val MAX_GLOBAL_FILES = 400
        private const val MAX_CONTACT_FILES = 80

        /**
         * Content key for one clip: SHA-256 of provider + voice + tone knobs + cleaned text.
         * The knob segment follows the engine: IndexTTS keys on emotion, VoxCPM2 on its
         * cfg_value / inference_timesteps pair (same text + voice but different knobs must not
         * share an entry). Null knobs keep the legacy layout so old IndexTTS entries still hit.
         */
        internal fun cacheKey(
            provider: String,
            voice: String,
            emotion: Double,
            text: String,
            cfgValue: Double? = null,
            timesteps: Int? = null,
        ): String {
            val knobs = if (cfgValue != null || timesteps != null) {
                "cfg=${cfgValue ?: 0.0};steps=${timesteps ?: 0}"
            } else {
                emotionKey(emotion)
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$provider\u0000$voice\u0000$knobs\u0000$text".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) } + ".wav"
        }
    }
}
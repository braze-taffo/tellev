package app.tellev.core.media

import app.tellev.core.provider.ComfyUiSettings
import kotlinx.serialization.Serializable

/**
 * Media auto-generation (port of the SillyTavern extension "media-auto-generation", image-only core).
 *
 * The chat message content is never mutated: `[image]prompt[/image]` tags stay in the message text
 * (so the LLM context keeps seeing the raw tag, exactly what the plugin's outbound regex scripts
 * restored). Generated media lives in [MediaRecord]s persisted per chat session, and the bubble
 * renderer splits text segments into media slots at display time.
 */

/** BBCode-style trigger tag; pair branch first, unclosed inline fallback second. */
const val DEFAULT_MEDIA_TAG_REGEX: String =
    """\[image\][ \t]*([\s\S]*?)[ \t]*\[/image\]|\[image\][ \t]*([^\n\[]+)"""

/** Default declare tag names (`MediaGenSettings.declareTags`); blank setting = capture off. */
const val DEFAULT_MEDIA_DECLARE_TAGS: String = "img_Declare,video_Declare"

/** Prompt cooldown before the same (normalized) prompt triggers a new generation again. */
const val DEFAULT_MEDIA_COOLDOWN_MS: Long = 180_000L

/** Timeout for ComfyUI object-info list fetches (models / samplers / loras / upscale models). */
const val DEFAULT_MEDIA_FETCH_TIMEOUT_SEC: Int = 20

/** Timeout for a single image generation request. */
const val DEFAULT_MEDIA_IMAGE_TIMEOUT_SEC: Int = 60

/** `[video]` trigger tag, same two-branch shape as the image regex (plugin videoRegex default). */
const val DEFAULT_MEDIA_VIDEO_TAG_REGEX: String =
    """\[video\][ \t]*([\s\S]*?)[ \t]*\[/video\]|\[video\][ \t]*([^\n\[]+)"""

/** Timeout for a single video generation request (multi-frame sampling takes minutes). */
const val DEFAULT_MEDIA_VIDEO_TIMEOUT_SEC: Int = 300

/** mediaType values (plugin mediaType select): disabled = no auto generation. */
const val MEDIA_TYPE_DISABLED = "disabled"
const val MEDIA_TYPE_IMAGE = "image"
const val MEDIA_TYPE_VIDEO = "video"

/** Video container extensions the output filename is checked against (plugin VIDEO_FORMATS). */
val MEDIA_VIDEO_FORMATS: Set<String> = setOf("mp4", "webm", "mov", "avi", "mkv")

@Serializable
data class PromptStyleEntry(
    val name: String = "",
    /** Positive prefix; may contain the literal `[%style%]` marker handled by the pipeline. */
    val prefix: String = "",
    val suffix: String = "",
    val negative: String = "",
    /** How many consecutive generations use this style while cycling; 0 = skipped when cycling. */
    val count: Int = 1,
    /** Style thumbnail as a compressed data URL (plugin stores an ST file path instead). */
    val image: String = "",
)

/** Named `[%beauty:name%]` token set; exactly one pack is active app-wide (plugin beautyPacks). */
@Serializable
data class MediaBeautyPack(
    val name: String = "",
    val items: Map<String, String> = emptyMap(),
)

/**
 * One 配置档 = a complete independent configuration set: 基础 trigger behavior + ComfyUI
 * connection (URL / auth / option lists) + workflow parameters + styles. Switching the active
 * preset swaps all of it at once; nothing image-generation related lives outside the preset.
 */
@Serializable
data class MediaGenPreset(
    val name: String,
    // ── 连接：ComfyUI 服务器跟档走 ──
    /** ComfyUI base URL, e.g. `http://192.168.1.10:8188`; blank falls back to the provider config. */
    val comfyUrl: String = "",
    /** Loaded from SecretStore for this profile and endpoint. Never part of a backup. */
    @kotlinx.serialization.Transient
    val comfyAuth: String = "",
    /** Option lists pulled by the connect button; the URL they were fetched from is inside. */
    val comfyListCache: ComfyListCache? = null,
    /** ComfyUI API-format workflow JSON with quoted `"%key%"` placeholders. */
    val workflowJson: String = "",
    // Generation parameters substituted into the workflow placeholders.
    val model: String = "",
    val sampler: String = "",
    val scheduler: String = "",
    val width: Int = 1024,
    val height: Int = 1024,
    val steps: Int = 20,
    val scale: Double = 7.0,
    val denoise: Double = 1.0,
    /** Negative seed = random per generation. */
    val seed: Long = -1L,
    val forceRandomSeed: Boolean = false,
    val styleCycle: Boolean = false,
    /** Style used when [styleCycle] is off; clamped into range at use time. */
    val activeStyleIndex: Int = 0,
    /** At least one entry: the style negative is the only negative-prompt source (plugin semantics). */
    val styles: List<PromptStyleEntry> = listOf(PromptStyleEntry()),
    /** Cycle cursor, persisted: generation consumes (row, used) even when it fails. */
    val styleCursorRow: Int = 0,
    val styleCursorUsed: Int = 0,
    /** Empty = no upscale injection; non-empty = model name injected before terminal image nodes. */
    val upscaleModel: String = "",
    // ── 基础：触发行为全部随档 ──
    val enabled: Boolean = true,
    /** image / video single-select; legacy disabled values coerce at load ([MediaGenSettingsStore]). */
    val mediaType: String = MEDIA_TYPE_IMAGE,
    /** JS-style regex literal allowed (`/.../gi`); plain pattern bodies also accepted. */
    val tagRegex: String = DEFAULT_MEDIA_TAG_REGEX,
    /** `[video]` trigger regex; active while [mediaType] is video (display scans keep both). */
    val videoRegex: String = DEFAULT_MEDIA_VIDEO_TAG_REGEX,
    /**
     * Comma-separated declare tag names (e.g. `img_Declare,video_Declare`): the description
     * block captured into [MediaRecord.declare]. Blank = no capture.
     */
    val declareTags: String = DEFAULT_MEDIA_DECLARE_TAGS,
    /** Prompt cooldown before the same (normalized) prompt triggers a new generation again. */
    val cooldownMs: Long = DEFAULT_MEDIA_COOLDOWN_MS,
    val fetchTimeoutSec: Int = DEFAULT_MEDIA_FETCH_TIMEOUT_SEC,
    val imageGenTimeoutSec: Int = DEFAULT_MEDIA_IMAGE_TIMEOUT_SEC,
    val videoGenTimeoutSec: Int = DEFAULT_MEDIA_VIDEO_TIMEOUT_SEC,
    /** Chat/gallery/test video playback default: false = start muted, sound on user gesture. */
    val videoDefaultSound: Boolean = false,
    /** Character name → fixed tag list; injected as `Name, tag` on prompt mention. */
    val characterTags: Map<String, String> = emptyMap(),
    /** Legacy flat `[%beauty:name%]` map; stays the fallback when no named packs exist. */
    val beautyPack: Map<String, String> = emptyMap(),
    /** Named packs; empty = the legacy flat [beautyPack] map is still the effective one. */
    val beautyPacks: List<MediaBeautyPack> = emptyList(),
    /** Globally active pack name; falls back to the first pack, then the legacy map. */
    val activeBeautyPack: String = "",
) {
    /** The beauty pack prompt expansion resolves against: active pack → first pack → legacy map. */
    fun effectiveBeautyPack(): Map<String, String> =
        beautyPacks.firstOrNull { it.name == activeBeautyPack }?.items
            ?: beautyPacks.firstOrNull()?.items
            ?: beautyPack

    /** Parsed [declareTags]: trimmed non-empty names; empty list = declare capture disabled. */
    fun effectiveDeclareTags(): List<String> =
        declareTags.split(',', '，', '、', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }

    /** Generation timeout seconds for the media type (plugin mediaGenTimeoutMs). */
    fun genTimeoutSec(mediaType: String): Int = when (mediaType) {
        MEDIA_TYPE_VIDEO -> videoGenTimeoutSec.takeIf { it > 0 } ?: DEFAULT_MEDIA_VIDEO_TIMEOUT_SEC
        else -> imageGenTimeoutSec.takeIf { it > 0 } ?: DEFAULT_MEDIA_IMAGE_TIMEOUT_SEC
    }

    /**
     * Media type of a tag whose match came from the [sourceIndex]-th entry of the merged
     * display-scan source list (image regex first, video second, blanks dropped). The matched
     * pattern decides the type — not a `[video]` literal prefix — so customized regexes keep
     * routing to the right generator. No video regex = everything is an image tag.
     */
    fun tagMediaType(sourceIndex: Int): String {
        if (videoRegex.trim().isEmpty()) return MEDIA_TYPE_IMAGE
        val videoIndex = if (tagRegex.trim().isEmpty()) 0 else 1
        return if (sourceIndex == videoIndex) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE
    }
}

/**
 * Plugin duplicatePreset: unique `"${name} copy"` (then `"${base} 2"`, `"${base} 3"` …),
 * per-entry style copies, cycle cursor reset so the copy starts from the first entry.
 * The caller activates the returned copy.
 */
fun MediaGenPreset.duplicated(occupiedNames: Collection<String>): MediaGenPreset {
    val base = "${name.ifBlank { "Preset" }} copy"
    var candidate = base
    var i = 2
    while (occupiedNames.any { it == candidate }) {
        candidate = "$base $i"
        i++
    }
    return copy(
        name = candidate,
        styles = styles.map { it.copy() },
        styleCursorRow = 0,
        styleCursorUsed = 0,
    )
}

// ── preset 编辑纯函数（连接页工具栏的落库规则，全部可单测） ──

/** 新建配置档：取最小未占用的「Preset n」并激活（plugin createPreset 的 getUniqueName 语义）。 */
fun MediaGenSettings.withNewPreset(): MediaGenSettings {
    val occupied = presets.mapTo(HashSet()) { it.name }
    var n = 1
    while ("Preset $n" in occupied) n++
    val name = "Preset $n"
    return copy(presets = presets + MediaGenPreset(name = name), activePresetName = name)
}

/** 删除指定配置档；激活指针失效时回落到剩余第一档（plugin deletePreset）。 */
fun MediaGenSettings.withoutPreset(name: String): MediaGenSettings {
    val remaining = presets.filterNot { it.name == name }
    val active = remaining.firstOrNull { it.name == activePresetName }?.name
        ?: remaining.firstOrNull()?.name
        ?: ""
    return copy(presets = remaining, activePresetName = active)
}

/**
 * 重命名当前激活配置档并同步 [MediaGenSettings.activePresetName]。空名/重名/无变化原样返回
 * ——名字是配置档唯一键，调用方（参数卡名称字段）负责提前校验并报错。
 */
fun MediaGenSettings.withActivePresetRenamed(newName: String): MediaGenSettings {
    val trimmed = newName.trim()
    val active = activePreset() ?: return this
    if (trimmed.isEmpty() || trimmed == active.name || presets.any { it.name == trimmed }) return this
    return copy(
        presets = presets.map { if (it.name == active.name) it.copy(name = trimmed) else it },
        activePresetName = if (activePresetName == active.name) trimmed else activePresetName,
    )
}

// ── 风格条目编辑纯函数（风格页网格/编辑器的落库规则） ──

/** 新增风格条目并选中新格（plugin mag_style_add_btn：追加 + activeStyleIndex 指向新条）。 */
fun MediaGenPreset.withStyleAdded(): MediaGenPreset = copy(
    styles = styles + PromptStyleEntry(),
    activeStyleIndex = styles.size,
)

/** 复制风格条目：副本追加到末尾并选中（app 扩展，原版无单条复制；越界原样返回）。 */
fun MediaGenPreset.withStyleDuplicated(index: Int): MediaGenPreset {
    if (index !in styles.indices) return this
    return copy(
        styles = styles + styles[index].copy(),
        activeStyleIndex = styles.size,
    )
}

/**
 * 删除风格条目（plugin mag_style_remove_btn）：选中条按新长度钳回；删中的是循环游标行时该行
 * `styleCursorUsed` 清零（现在指向挤上来的下一条），删游标之前的行时 `styleCursorRow` 前移一位。
 * 取模与快进由 MediaPromptPipeline.pickPromptStyle 二道自愈。
 */
fun MediaGenPreset.withStyleRemoved(index: Int): MediaGenPreset {
    if (index !in styles.indices) return this
    val remaining = styles.filterIndexed { i, _ -> i != index }
    return copy(
        styles = remaining,
        activeStyleIndex = if (remaining.isEmpty()) 0 else activeStyleIndex.coerceIn(0, remaining.lastIndex),
        styleCursorRow = if (styleCursorRow > index) styleCursorRow - 1 else styleCursorRow,
        styleCursorUsed = if (styleCursorRow == index) 0 else styleCursorUsed,
    )
}

/**
 * ComfyUI option lists cached across sessions (plugin comfyListCache): the connect button
 * refreshes them, the model/sampler/scheduler dropdowns and LoRA/upscale chips read them
 * without reconnecting. Reset when a connect against the same URL fails entirely.
 */
@Serializable
data class ComfyListCache(
    val url: String = "",
    val checkpoints: List<String> = emptyList(),
    /** value → display label for diffusion-model entries ("UNet: x" / "GGUF: x"). */
    val checkpointLabels: Map<String, String> = emptyMap(),
    val samplers: List<String> = emptyList(),
    val schedulers: List<String> = emptyList(),
    val loras: List<String> = emptyList(),
    val upscaleModels: List<String> = emptyList(),
)

/**
 * Media generation settings root: a list of fully independent 配置档 plus the active pointer.
 * Everything — 基础 trigger behavior, ComfyUI connection, workflow parameters, styles — lives
 * inside [MediaGenPreset], so switching presets swaps the whole configuration set at once.
 *
 * The `val`/fun members below keep the historic global-field names, delegating to the active
 * preset (with preset defaults when none exists yet), so generation / scan / wechat call sites
 * read `settings.comfyUrl`, `settings.tagRegex`, … unchanged while the values actually follow
 * the active preset.
 */
@Serializable
data class MediaGenSettings(
    val presets: List<MediaGenPreset> = emptyList(),
    val activePresetName: String = "",
) {
    fun activePreset(): MediaGenPreset? =
        presets.firstOrNull { it.name == activePresetName } ?: presets.firstOrNull()

    /** Accessor basis: the active preset, or preset defaults when none exists yet. */
    private fun effective(): MediaGenPreset = activePreset() ?: MediaGenPreset(name = "")

    val enabled: Boolean get() = effective().enabled
    val mediaType: String get() = effective().mediaType
    val tagRegex: String get() = effective().tagRegex
    val videoRegex: String get() = effective().videoRegex
    val declareTags: String get() = effective().declareTags
    val cooldownMs: Long get() = effective().cooldownMs
    val fetchTimeoutSec: Int get() = effective().fetchTimeoutSec
    val imageGenTimeoutSec: Int get() = effective().imageGenTimeoutSec
    val videoGenTimeoutSec: Int get() = effective().videoGenTimeoutSec
    val videoDefaultSound: Boolean get() = effective().videoDefaultSound
    val characterTags: Map<String, String> get() = effective().characterTags
    val beautyPack: Map<String, String> get() = effective().beautyPack
    val beautyPacks: List<MediaBeautyPack> get() = effective().beautyPacks
    val activeBeautyPack: String get() = effective().activeBeautyPack
    val comfyUrl: String get() = effective().comfyUrl
    val comfyListCache: ComfyListCache? get() = effective().comfyListCache

    /** True when ComfyUI generation can run: an active preset with a pasted workflow. */
    fun comfyGenerationReady(): Boolean = activePreset()?.workflowJson?.isNotBlank() == true

    fun effectiveBeautyPack(): Map<String, String> = effective().effectiveBeautyPack()

    fun effectiveDeclareTags(): List<String> = effective().effectiveDeclareTags()

    fun genTimeoutSec(mediaType: String): Int = effective().genTimeoutSec(mediaType)

    fun tagMediaType(sourceIndex: Int): String = effective().tagMediaType(sourceIndex)
}

enum class MediaGenStatus { IDLE, QUEUED, GENERATING, DONE, ERROR }

/**
 * Map a preset onto the ComfyUI adapter request settings. Shared by the media generation queue
 * and the manual "生成图片" button so both run the exact same substitution set. Pass
 * [workflowJson] when upscale injection already rewired a copy of the workflow.
 */
fun MediaGenPreset.toComfyUiSettings(
    negativePrompt: String,
    workflowJson: String = this.workflowJson,
): ComfyUiSettings = ComfyUiSettings(
    workflowJson = workflowJson,
    negativePrompt = negativePrompt,
    steps = steps,
    cfgScale = scale,
    width = width,
    height = height,
    sampler = sampler,
    scheduler = scheduler,
    seed = if (forceRandomSeed) -1L else seed,
    denoise = denoise,
)

/**
 * One media slot keyed by `sessionId:messageId:occurrence`. The message content keeps the raw
 * `[image]` tag; this record carries the resolved media and everything needed to display it.
 */
@Serializable
data class MediaRecord(
    val id: String,
    val sessionId: String,
    val messageId: String,
    /** 0-based index of this occurrence within its message (duplicate prompts get distinct ids). */
    val occurrence: Int,
    /** Queue key: cooldown / in-flight lock. Occurrence-suffixed for duplicate prompts. */
    val promptHash: String,
    val rawPrompt: String,
    /** Fully assembled prompt snapshot (character tags + style prefix/suffix + beauty pack). */
    val finalPrompt: String = "",
    /** Prompt-adjacent `[img_Declare]` / `<pic_Declare>` description, when present. */
    val declare: String? = null,
    /** Style entry name used for this generation, when one applied. */
    val prefixName: String? = null,
    val status: MediaGenStatus = MediaGenStatus.IDLE,
    /** Path relative to the data root, e.g. `user/images/mag-....png`. */
    val relativePath: String? = null,
    /** "image" | "video" (plugin record mediaType); defaults keep old records as images. */
    val mediaType: String = MEDIA_TYPE_IMAGE,
    /** Actual container extension of [relativePath] ("png"/"mp4"/...; plugin format). */
    val format: String = "png",
    /** Extracted first-frame poster for video records, path relative to the data root. */
    val posterPath: String? = null,
    val error: String? = null,
    val createdAtMillis: Long = 0L,
) {
    fun slotKey(): String = slotKey(sessionId, messageId, occurrence)

    companion object {
        fun slotKey(sessionId: String, messageId: String, occurrence: Int): String =
            "$sessionId:$messageId:$occurrence"
    }
}

/**
 * Re-key persisted records after a fresh scan of the same message. An edited floor (or one
 * finalized under an older, misnumbering scan) can hold records whose occurrence no longer
 * matches the current text. Matching by [MediaRecord.promptHash] moves every existing
 * generation to the slot its prompt now occupies — nothing regenerates, and hashes without
 * a record fall through to the caller's fresh-creation path. Records whose prompt vanished
 * from the text (tag removed, or the media type flipped) stay where they are.
 */
object MediaRecordRescan {
    /**
     * Media type a scanned tag would generate ("image" unless the tag is a `[video]` tag),
     * matching the trigger loop's own derivation.
     */
    fun mediaTypeOf(tag: MediaTagScanner.ScannedMediaTag): String =
        if (tag.originalTag.startsWith("[video]", ignoreCase = true)) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE

    /**
     * Occurrence-aligned copy of [records]. Only records of [messageId] whose promptHash
     * matches a scanned tag (with the same media type) move to that tag's slot; a moved
     * record wins a slot over a stale one still sitting on it. The list is returned
     * unchanged when nothing needs to move.
     */
    fun rekey(
        records: List<MediaRecord>,
        tags: List<MediaTagScanner.ScannedMediaTag>,
        sessionId: String,
        messageId: String,
    ): List<MediaRecord> {
        val tagsByHash = tags.associateBy { it.promptHash }
        val moved = mutableListOf<MediaRecord>()
        val kept = mutableListOf<MediaRecord>()
        for (record in records) {
            if (record.messageId != messageId) {
                kept += record
                continue
            }
            val tag = tagsByHash[record.promptHash]
            if (tag == null || mediaTypeOf(tag) != record.mediaType) {
                kept += record
                continue
            }
            val slotId = MediaRecord.slotKey(sessionId, messageId, tag.occurrence)
            if (slotId == record.id) {
                kept += record
                continue
            }
            moved += record.copy(id = slotId, occurrence = tag.occurrence)
        }
        if (moved.isEmpty()) return records
        val movedTargets = moved.mapTo(mutableSetOf()) { it.id }
        return moved + kept.filterNot { it.id in movedTargets }
    }
}

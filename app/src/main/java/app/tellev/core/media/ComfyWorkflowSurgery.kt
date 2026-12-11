package app.tellev.core.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.math.floor
import kotlin.random.Random

/**
 * ComfyUI workflow JSON surgery, ported from the media-auto-generation SillyTavern extension
 * (index.js L655-L780 placeholders + upscale injection, L2770-L2961 LoRA graph surgery).
 *
 * All operations parse the API-format graph (`{ "3": { class_type, inputs } }`), mutate it,
 * and return the re-encoded text; invalid input JSON is returned untouched (the plugin's
 * "skip and let the backend report it" behavior).
 */
object ComfyWorkflowSurgery {

    /** Placeholder keys supported inside quoted `"%key%"` markers (plugin L664). */
    val SUPPORTED_PLACEHOLDERS = listOf(
        "model", "sampler", "scheduler", "width", "height", "steps",
        "scale", "denoise", "seed", "prompt", "negative_prompt",
    )

    private val json = Json { ignoreUnknownKeys = true }

    private fun encode(element: JsonElement): String = json.encodeToString(JsonElement.serializer(), element)

    /**
     * Quoted placeholder replacement on the raw JSON text: `"%key%"` → `JSON.stringify(value)`.
     * The seed is randomized when [forceRandomSeed] is set or the preset seed is negative.
     */
    fun applyWorkflowPlaceholders(
        workflowJson: String,
        preset: MediaGenPreset,
        prompt: String,
        negativePrompt: String,
        forceRandomSeed: Boolean = false,
    ): String {
        val seed = if (forceRandomSeed || preset.seed < 0) {
            floor(Random.nextDouble() * 1_000_000_000).toLong()
        } else {
            preset.seed
        }
        var workflow = workflowJson
        val replacements: Map<String, JsonPrimitive> = mapOf(
            "model" to JsonPrimitive(preset.model),
            "sampler" to JsonPrimitive(preset.sampler),
            "scheduler" to JsonPrimitive(preset.scheduler),
            "width" to JsonPrimitive(preset.width),
            "height" to JsonPrimitive(preset.height),
            "steps" to JsonPrimitive(preset.steps),
            "scale" to JsonPrimitive(preset.scale),
            "denoise" to JsonPrimitive(preset.denoise),
            "seed" to JsonPrimitive(seed),
            "prompt" to JsonPrimitive(prompt),
            "negative_prompt" to JsonPrimitive(negativePrompt),
        )
        for ((key, value) in replacements) {
            workflow = workflow.replace("\"%$key%\"", encode(value))
        }
        return workflow
    }

    // ------------------------------------------------------------------
    // Upscale injection (plugin L709-L769)
    // ------------------------------------------------------------------

    /**
     * Inject `UpscaleModelLoader` + `ImageUpscaleWithModel` before every terminal image
     * output node (same-source terminals share one upscale node). A workflow that already
     * wires an upscale chain only gets the loader's `model_name` overwritten. Returns the
     * original text when the JSON is invalid or no terminal node exists.
     */
    fun injectUpscale(workflowJson: String, modelName: String): String {
        if (modelName.isBlank()) return workflowJson
        val parsed = parse(workflowJson) ?: return workflowJson

        val wiredLoaderIds = mutableSetOf<String>()
        for ((id, node) in parsed) {
            val ref = node.nodeInputs()?.get("upscale_model")
            if (node.field("class_type")?.jsonContent() == "ImageUpscaleWithModel" &&
                ref.isNodeRef() &&
                parsed[ref.refId()].field("class_type")?.jsonContent() == "UpscaleModelLoader"
            ) {
                wiredLoaderIds += ref.refId()
            }
        }
        if (wiredLoaderIds.isNotEmpty()) {
            val updated = parsed.toMutableMap()
            for (loaderId in wiredLoaderIds) {
                setNodeInput(updated, loaderId, "model_name", JsonPrimitive(modelName))
            }
            return stringify(JsonObject(updated))
        }

        val referenced = mutableSetOf<String>()
        for (node in parsed.values) {
            val inputs = node.nodeInputs() ?: continue
            for ((_, value) in inputs) {
                if (value.isNodeRef()) referenced += value.refId()
            }
        }
        data class Terminal(val id: String, val sourceId: String, val sourceSlot: Int)
        val terminals = parsed.mapNotNull { (id, node) ->
            val img = node.nodeInputs()?.get("images") ?: return@mapNotNull null
            if (id !in referenced && img.isNodeRef() && parsed.containsKey(img.refId())) {
                Terminal(id, img.refId(), img.refSlot())
            } else {
                null
            }
        }
        if (terminals.isEmpty()) return workflowJson

        val updated = parsed.toMutableMap()
        val loaderId = nextNodeId(updated)
        updated[loaderId] = JsonObject(
            mapOf(
                "inputs" to JsonObject(mapOf("model_name" to JsonPrimitive(modelName))),
                "class_type" to JsonPrimitive("UpscaleModelLoader"),
            ),
        )
        var nextId = loaderId.toInt() + 1
        val upscaleIdBySource = HashMap<String, String>()
        for (terminal in terminals) {
            val key = "${terminal.sourceId}\u0000${terminal.sourceSlot}"
            val upId = upscaleIdBySource.getOrPut(key) {
                val id = (nextId++).toString()
                updated[id] = JsonObject(
                    mapOf(
                        "inputs" to JsonObject(
                            mapOf(
                                "upscale_model" to ref(loaderId, 0),
                                "image" to ref(terminal.sourceId, terminal.sourceSlot),
                            ),
                        ),
                        "class_type" to JsonPrimitive("ImageUpscaleWithModel"),
                    ),
                )
                id
            }
            setNodeInput(updated, terminal.id, "images", ref(upId, 0))
        }
        return stringify(JsonObject(updated))
    }

    // ------------------------------------------------------------------
    // LoRA graph surgery (plugin L2770-L2961)
    // ------------------------------------------------------------------

    data class LoraNode(val nodeId: String, val loraName: String, val strengthModel: Double)

    fun extractLoras(workflowJson: String): List<LoraNode> {
        val parsed = parse(workflowJson) ?: return emptyList()
        return parsed.mapNotNull { (nodeId, node) ->
            val inputs = node.nodeInputs() ?: return@mapNotNull null
            val name = (inputs["lora_name"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }
                ?: return@mapNotNull null
            val strength = inputs["strength_model"]?.jsonNumber() ?: return@mapNotNull null
            LoraNode(nodeId, name.content, strength)
        }
    }

    /**
     * Append a LoRA at the model-chain tail (closest to samplers). Class follows the tail
     * LoRA (`LoraLoader` only when its clip wiring is valid), otherwise `LoraLoaderModelOnly`.
     * Returns the updated workflow text, or null when no model chain exists.
     */
    fun addLora(workflowJson: String, loraName: String): String? {
        val name = loraName.trim()
        if (name.isEmpty()) return null
        val parsed = parse(workflowJson) ?: return null

        val loras = extractLoras(workflowJson)
        var tail: LoraNode? = null
        if (loras.isNotEmpty()) {
            val upstreamRefs = loras.mapNotNull { lora ->
                parsed[lora.nodeId]?.nodeInputs()?.get("model")?.takeIf { it.isNodeRef() }
                    ?.let { "${it.refId()}\u0000${it.refSlot()}" }
            }.toSet()
            tail = loras.firstOrNull { "${it.nodeId}\u00000" !in upstreamRefs } ?: loras.first()
        }

        var cls = "LoraLoaderModelOnly"
        val sourceRef: Pair<String, Int>
        var clipRef: JsonElement? = null
        if (tail != null) {
            sourceRef = tail.nodeId to 0
            cls = parsed[tail.nodeId].field("class_type")?.jsonContent() ?: cls
            if (cls == "LoraLoader") {
                clipRef = parsed[tail.nodeId]?.nodeInputs()?.get("clip")
                if (!clipRef.isNodeRef()) {
                    cls = "LoraLoaderModelOnly"
                    clipRef = null
                }
            }
        } else {
            val found = parsed.values.firstNotNullOfOrNull { node ->
                node.nodeInputs()?.get("model")?.takeIf { it.isNodeRef() && parsed.containsKey(it.refId()) }
            } ?: return null
            sourceRef = found.refId() to found.refSlot()
        }

        val updated = parsed.toMutableMap()
        val newId = nextNodeId(updated)
        repointRefs(updated, sourceRef.first) { slot ->
            when {
                slot == sourceRef.second -> ref(newId, 0)
                cls == "LoraLoader" && slot == 1 -> ref(newId, 1)
                else -> null
            }
        }
        val inputs = buildMap {
            put("lora_name", JsonPrimitive(name))
            put("strength_model", JsonPrimitive(1.0))
            put("model", ref(sourceRef.first, sourceRef.second))
            if (cls == "LoraLoader" && clipRef != null) {
                put("strength_clip", JsonPrimitive(1.0))
                put("clip", clipRef)
            }
        }
        updated[newId] = JsonObject(mapOf("inputs" to JsonObject(inputs), "class_type" to JsonPrimitive(cls)))
        return stringify(JsonObject(updated))
    }

    /** Remove a LoRA node and re-route consumers to its upstream model/clip references. */
    fun removeLora(workflowJson: String, nodeId: String): String {
        val parsed = parse(workflowJson) ?: return workflowJson
        val node = parsed[nodeId] ?: return workflowJson
        val modelRef = node.nodeInputs()?.get("model")?.takeIf { it.isNodeRef() }
        val clipRef = node.nodeInputs()?.get("clip")?.takeIf { it.isNodeRef() }

        val updated = parsed.toMutableMap()
        updated.remove(nodeId)
        repointRefs(updated, nodeId) { slot ->
            when (slot) {
                0 -> modelRef
                1 -> clipRef
                else -> null
            }
        }
        return stringify(JsonObject(updated))
    }

    /**
     * Rewrite one LoRA node's strength_model in place (plugin setLoraStrengthInJson). A
     * string-typed old value (e.g. `"0.8"`) stays string-typed so the JSON shape never shifts.
     */
    fun setLoraStrength(workflowJson: String, nodeId: String, strength: Double): String {
        val parsed = parse(workflowJson) ?: return workflowJson
        val node = parsed[nodeId] as? JsonObject ?: return workflowJson
        val inputs = node.nodeInputs() ?: return workflowJson
        val old = inputs["strength_model"] as? JsonPrimitive ?: return workflowJson
        val replacement = if (old.isString) JsonPrimitive(strength.toString()) else JsonPrimitive(strength)
        val updatedInputs = JsonObject(inputs.toMutableMap().apply { put("strength_model", replacement) })
        val updatedNode = JsonObject(node.toMutableMap().apply { put("inputs", updatedInputs) })
        return stringify(JsonObject(parsed.toMutableMap().apply { put(nodeId, updatedNode) }))
    }

    /** Rewire every input referencing `[fromId, slot]` to [slotReplacer]'s replacement. */
    private fun repointRefs(
        parsed: MutableMap<String, JsonElement>,
        fromId: String,
        slotReplacer: (Int) -> JsonElement?,
    ): Int {
        var count = 0
        for ((nodeId, node) in parsed) {
            val inputs = node.nodeInputs() ?: continue
            val mutableInputs = inputs.toMutableMap()
            var changed = false
            for ((key, value) in inputs) {
                if (!value.isNodeRef() || value.refId() != fromId) continue
                val replacement = slotReplacer(value.refSlot()) ?: continue
                mutableInputs[key] = replacement
                changed = true
                count++
            }
            if (changed) {
                parsed[nodeId] = JsonObject(
                    (node as JsonObject).toMutableMap().apply { put("inputs", JsonObject(mutableInputs)) },
                )
            }
        }
        return count
    }

    // ------------------------------------------------------------------
    // Json plumbing
    // ------------------------------------------------------------------

    private fun parse(workflowJson: String): JsonObject? =
        runCatching { json.parseToJsonElement(workflowJson).jsonObject }.getOrNull()

    private fun stringify(parsed: JsonObject): String = encode(parsed)

    private fun nextNodeId(parsed: Map<String, JsonElement>): String =
        ((parsed.keys.maxOfOrNull { it.toIntOrNull() ?: 0 } ?: 0) + 1).toString()

    private fun ref(id: String, slot: Int): JsonArray = JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(slot)))

    private fun JsonElement?.nodeInputs(): JsonObject? = (this as? JsonObject)?.get("inputs") as? JsonObject

    private fun JsonElement?.jsonContent(): String? = (this as? JsonPrimitive)?.content

    private fun JsonElement?.jsonNumber(): Double? =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()

    /** `[nodeId, slot]` reference; slot must be a JSON number (plugin checks `typeof === 'number'`). */
    private fun JsonElement?.isNodeRef(): Boolean {
        val array = this as? JsonArray ?: return false
        if (array.size != 2) return false
        val id = array[0] as? JsonPrimitive ?: return false
        val slot = array[1] as? JsonPrimitive ?: return false
        return id.content.isNotEmpty() && !slot.isString && slot.content.toDoubleOrNull() != null
    }

    private fun JsonElement?.refId(): String =
        ((this as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.content.orEmpty()

    private fun JsonElement?.refSlot(): Int =
        ((this as? JsonArray)?.getOrNull(1) as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0

    private fun JsonElement?.field(name: String): JsonElement? = (this as? JsonObject)?.get(name)

    private fun setNodeInput(map: MutableMap<String, JsonElement>, nodeId: String, key: String, value: JsonElement) {
        val node = map[nodeId] as? JsonObject ?: return
        val inputs = node["inputs"] as? JsonObject ?: return
        map[nodeId] = JsonObject(
            node.toMutableMap().apply { put("inputs", JsonObject(inputs.toMutableMap().apply { put(key, value) })) },
        )
    }

}

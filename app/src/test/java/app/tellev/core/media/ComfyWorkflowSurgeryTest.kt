package app.tellev.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComfyWorkflowSurgeryTest {

    /** Minimal but realistic ComfyUI API-format graph. */
    private val baseWorkflow = """
        {
          "3": {"inputs": {"seed": "%seed%", "steps": 4, "cfg": 2.5, "model": ["4", 0], "positive": ["6", 0], "negative": ["7", 0], "latent_image": ["5", 0]}, "class_type": "KSampler"},
          "4": {"inputs": {"ckpt_name": "a.safetensors"}, "class_type": "CheckpointLoaderSimple"},
          "5": {"inputs": {"width": "%width%", "height": "%height%", "batch_size": 1}, "class_type": "EmptyLatentImage"},
          "6": {"inputs": {"text": "%prompt%"}, "class_type": "CLIPTextEncode"},
          "7": {"inputs": {"text": "%negative_prompt%"}, "class_type": "CLIPTextEncode"},
          "8": {"inputs": {"samples": ["3", 0], "vae": ["4", 2]}, "class_type": "VAEDecode"},
          "9": {"inputs": {"filename_prefix": "c", "images": ["8", 0]}, "class_type": "SaveImage"}
        }
    """.trimIndent()

    // ------------------------------------------------------------------
    // Placeholders
    // ------------------------------------------------------------------

    private val preset = MediaGenPreset(
        name = "p",
        workflowJson = baseWorkflow,
        model = "m.safetensors",
        sampler = "euler",
        scheduler = "normal",
        width = 512,
        height = 768,
        steps = 20,
        scale = 7.0,
        denoise = 1.0,
        seed = 42,
    )

    @Test
    fun `quoted placeholders are replaced with json values`() {
        val out = ComfyWorkflowSurgery.applyWorkflowPlaceholders(baseWorkflow, preset, "a \"quoted\" 提示", "bad")
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject()
        assertEquals("a \"quoted\" 提示", parsed.text("6", "text"))
        assertEquals("bad", parsed.text("7", "text"))
        assertEquals(42L, parsed.long("3", "seed"))
        assertEquals(512L, parsed.long("5", "width"))
        assertEquals(768L, parsed.long("5", "height"))
    }

    @Test
    fun `negative seed randomizes within range and stays valid json`() {
        val out = ComfyWorkflowSurgery.applyWorkflowPlaceholders(baseWorkflow, preset.copy(seed = -1), "p", "n")
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject()
        val seed = parsed.long("3", "seed")
        assertTrue(seed in 0 until 1_000_000_000L)
    }

    @Test
    fun `forceRandomSeed overrides fixed seed`() {
        val out = ComfyWorkflowSurgery.applyWorkflowPlaceholders(baseWorkflow, preset, "p", "n", forceRandomSeed = true)
        val seed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject().long("3", "seed")
        assertTrue(seed in 0 until 1_000_000_000L)
    }

    // ------------------------------------------------------------------
    // Upscale injection
    // ------------------------------------------------------------------

    @Test
    fun `upscale chain is injected before terminal node`() {
        val out = ComfyWorkflowSurgery.injectUpscale(baseWorkflow, "4x-ultrasharp")
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject()
        // Node 9 (SaveImage) no longer consumes node 8 directly; it consumes an ImageUpscaleWithModel.
        val saveImages = parsed.node("9").inputs()["images"]!!.toString()
        val upscaleId = saveImages.substringAfter("[\"").substringBefore("\"")
        assertEquals("ImageUpscaleWithModel", parsed.node(upscaleId)["class_type"]?.toString().orEmpty().trim('"'))
        val loaderRef = parsed.node(upscaleId).inputs()["upscale_model"].toString()
        val loaderId = loaderRef.substringAfter("[\"").substringBefore("\"")
        assertEquals("UpscaleModelLoader", parsed.node(loaderId)["class_type"]?.toString().orEmpty().trim('"'))
        assertEquals("\"4x-ultrasharp\"", parsed.node(loaderId).inputs()["model_name"].toString())
        // The upscale node consumes the old terminal source (VAEDecode node 8).
        assertTrue(parsed.node(upscaleId).inputs()["image"].toString().contains("\"8\""))
    }

    @Test
    fun `already wired upscale chain only overwrites loader model name`() {
        val injected = ComfyWorkflowSurgery.injectUpscale(baseWorkflow, "first-model")
        val nodeCount = kotlinx.serialization.json.Json.parseToJsonElement(injected).jsonObject().size
        val again = ComfyWorkflowSurgery.injectUpscale(injected, "second-model")
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(again).jsonObject()
        assertEquals(nodeCount, parsed.size)
        assertTrue(parsed.toString().contains("\"second-model\""))
    }

    @Test
    fun `invalid json is returned untouched`() {
        assertEquals("not json", ComfyWorkflowSurgery.injectUpscale("not json", "m"))
    }

    // ------------------------------------------------------------------
    // LoRA surgery
    // ------------------------------------------------------------------

    /** loader 4 → LoraLoader 10 (model [4,0], clip [4,1]) → sampler 3.model [10,0]. */
    private val loraWorkflow = """
        {
          "3": {"inputs": {"model": ["10", 0]}, "class_type": "KSampler"},
          "4": {"inputs": {"ckpt_name": "x"}, "class_type": "CheckpointLoaderSimple"},
          "10": {"inputs": {"lora_name": "a.safetensors", "strength_model": 1, "model": ["4", 0], "strength_clip": 1, "clip": ["4", 1]}, "class_type": "LoraLoader"}
        }
    """.trimIndent()

    @Test
    fun `extractLoras finds nodes with numeric strength`() {
        val loras = ComfyWorkflowSurgery.extractLoras(loraWorkflow)
        assertEquals(1, loras.size)
        assertEquals("10", loras[0].nodeId)
        assertEquals("a.safetensors", loras[0].loraName)
    }

    @Test
    fun `addLora chains after the tail and repoints consumers`() {
        val out = ComfyWorkflowSurgery.addLora(loraWorkflow, "b.safetensors")!!
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject()
        val bId = parsed.entries.first { it.value.toString().contains("b.safetensors") }.key
        // New LoRA consumes the old tail (10, 0) and inherits LoraLoader with clip wiring.
        assertTrue(parsed.node(bId).inputs()["model"].toString().contains("\"10\""))
        assertEquals("LoraLoader", parsed.node(bId)["class_type"]?.toString()?.trim('"'))
        assertTrue(parsed.node(bId).inputs()["clip"].toString().contains("\"4\""))
        // Sampler repointed to the new node.
        assertTrue(parsed.node("3").inputs()["model"].toString().contains("\"$bId\""))
    }

    @Test
    fun `addLora without any model chain returns null`() {
        val noChain = """{"5": {"inputs": {"x": 1}, "class_type": "Nothing"}}"""
        assertNull(ComfyWorkflowSurgery.addLora(noChain, "b.safetensors"))
    }

    @Test
    fun `removeLora bypasses consumers back upstream`() {
        val withB = ComfyWorkflowSurgery.addLora(loraWorkflow, "b.safetensors")!!
        val parsedBefore = kotlinx.serialization.json.Json.parseToJsonElement(withB).jsonObject()
        val bId = parsedBefore.entries.first { it.value.toString().contains("b.safetensors") }.key
        val after = ComfyWorkflowSurgery.removeLora(withB, bId)
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(after).jsonObject()
        assertTrue(!parsed.containsKey(bId))
        assertTrue(parsed.node("3").inputs()["model"].toString().contains("\"10\""))
        assertTrue(parsed.toString().contains("a.safetensors"))
    }

    @Test
    fun `setLoraStrength rewrites the number and keeps other fields`() {
        val out = ComfyWorkflowSurgery.setLoraStrength(loraWorkflow, "10", 0.75)
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject()
        assertEquals(0.75, parsed.node("10").inputs()["strength_model"]!!.jsonPrimitive().content.toDouble(), 1e-9)
        assertEquals("LoraLoader", parsed.node("10")["class_type"]?.toString()?.trim('"'))
        assertEquals("a.safetensors", parsed.node("10").inputs()["lora_name"]?.toString()?.trim('"'))
    }

    @Test
    fun `setLoraStrength preserves a string-typed strength`() {
        val quoted = loraWorkflow.replace("\"strength_model\": 1", "\"strength_model\": \"0.8\"")
        val out = ComfyWorkflowSurgery.setLoraStrength(quoted, "10", 0.75)
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject()
        val primitive = parsed.node("10").inputs()["strength_model"]!!.jsonPrimitive()
        // The plugin keeps a quoted original quoted so the JSON shape never shifts.
        assertEquals("\"0.75\"", primitive.toString())
    }

    // ------------------------------------------------------------------
    // tiny json helpers
    // ------------------------------------------------------------------

    private fun kotlinx.serialization.json.JsonElement.jsonObject(): kotlinx.serialization.json.JsonObject = this as kotlinx.serialization.json.JsonObject

    private fun kotlinx.serialization.json.JsonObject.node(id: String): kotlinx.serialization.json.JsonObject =
        this[id] as kotlinx.serialization.json.JsonObject

    private fun kotlinx.serialization.json.JsonObject.inputs(): kotlinx.serialization.json.JsonObject =
        this["inputs"] as kotlinx.serialization.json.JsonObject

    private fun kotlinx.serialization.json.JsonElement.jsonPrimitive(): kotlinx.serialization.json.JsonPrimitive =
        this as kotlinx.serialization.json.JsonPrimitive

    private fun kotlinx.serialization.json.JsonObject.text(a: String, b: String): String {
        val node = node(a).inputs()[b] as? kotlinx.serialization.json.JsonPrimitive
            ?: error("field $b missing in node $a")
        return node.content
    }

    private fun kotlinx.serialization.json.JsonObject.long(a: String, b: String): Long {
        val node = node(a).inputs()[b] as? kotlinx.serialization.json.JsonPrimitive
            ?: error("field $b missing in node $a")
        return node.content.toLong()
    }
}

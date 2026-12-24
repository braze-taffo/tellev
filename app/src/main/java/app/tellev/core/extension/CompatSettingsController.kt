package app.tellev.core.extension

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException

internal data class CompatSettings(
    val ejs: EjsTemplateSettings,
    val helper: TavernHelperSettings,
)

/** Serializes UI saves, API patches and startup hydration for this store. */
internal class CompatSettingsController(private val store: ExtensionSettingsStore) {
    private val lock = Mutex()
    private val current = MutableStateFlow<CompatSettings?>(null)
    val state = current.asStateFlow()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    // Bound once by the graph, after the router and host have both been created.
    var onApplied: ((CompatSettings) -> Unit)? = null

    private suspend fun read() = CompatSettings(store.readEjsTemplateSettings(), store.readTavernHelperSettings())

    private fun publish(value: CompatSettings) {
        onApplied?.invoke(value)
        current.value = value
    }

    suspend fun snapshot(): CompatSettings = lock.withLock {
        // Generic extension writes can also change these files between API requests.
        read().also { if (it != current.value) publish(it) }
    }

    suspend fun save(ejs: EjsTemplateSettings? = null, helper: TavernHelperSettings? = null) =
        lock.withLock { persist(ejs, helper) }

    suspend fun patch(body: JsonObject, beforeWrite: (CompatSettings) -> Unit = {}) = lock.withLock {
        val before = read()
        beforeWrite(before)
        // Merge nested fields before decoding. Validate both modules before the first write.
        val ejs = body["EjsTemplate"]?.let {
            val base = json.encodeToJsonElement(EjsTemplateSettings.serializer(), before.ejs)
            json.decodeFromJsonElement(EjsTemplateSettings.serializer(), mergeSettings(base, it))
        }
        val helper = body["tavern_helper"]?.let {
            val base = json.encodeToJsonElement(TavernHelperSettings.serializer(), before.helper)
            json.decodeFromJsonElement(TavernHelperSettings.serializer(), mergeSettings(base, it))
        }
        persist(ejs, helper)
    }

    private suspend fun persist(ejs: EjsTemplateSettings?, helper: TavernHelperSettings?) {
        var secondWritePending = false
        try {
            if (ejs != null) {
                store.saveEjsTemplateSettings(ejs)
                secondWritePending = helper != null
            }
            if (helper != null) store.saveTavernHelperSettings(helper)
            secondWritePending = false
            publish(read())
        } catch (failure: Exception) {
            // A cancelled IO dispatch may already have committed. Reconcile under the same lock.
            withContext(NonCancellable) {
                current.value = null
                try {
                    publish(read())
                } catch (recovery: Exception) {
                    if (failure !== recovery) failure.addSuppressed(recovery)
                }
            }
            if (failure is CancellationException) throw failure
            if (secondWritePending) throw PartialSettingsSave(failure)
            throw IOException("Could not apply extension settings", failure)
        }
    }
}

internal class PartialSettingsSave(cause: Exception) :
    IOException("EjsTemplate was saved, tavern_helper failed", cause)

internal fun mergeSettings(before: JsonElement?, after: JsonElement): JsonElement =
    if (before is JsonObject && after is JsonObject) {
        JsonObject(before + after.mapValues { (key, value) -> mergeSettings(before[key], value) })
    } else after

package app.tellev.core.wechat

import app.tellev.core.security.SecretStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keys stay in the device keystore. A copied profile id must not transfer a key to a new server. */
internal class WechatApiCredentials(private val secrets: SecretStore) {
    suspend fun load(profileId: String, baseUrl: String): String = mutex.withLock {
        val id = customApiSecretId(profileId)
        val value = secrets.readSecret(id) ?: return@withLock ""
        val endpoint = baseUrl.trim().trimEnd('/')
        if (!validEndpoint(endpoint)) return@withLock ""
        if (!value.startsWith(PREFIX)) {
            // Bind the pre-profile key on its first read at the original endpoint.
            secrets.putSecret(id, PREFIX + endpoint + "\n" + value)
            return@withLock value
        }
        val bound = value.removePrefix(PREFIX)
        if (bound.substringBefore('\n') == endpoint) bound.substringAfter('\n', "") else ""
    }

    private fun encode(baseUrl: String, key: String): String? {
        val endpoint = baseUrl.trim().trimEnd('/')
        val normalized = key.trim()
        if (normalized.isEmpty()) return null
        require(validEndpoint(endpoint))
        return PREFIX + endpoint + "\n" + normalized
    }

    private suspend fun replace(id: String, value: String?) {
        if (value == null) secrets.deleteSecret(id) else secrets.putSecret(id, value)
    }

    suspend fun save(profileId: String, baseUrl: String, key: String) = mutex.withLock {
        require(profileId.isNotBlank())
        val id = customApiSecretId(profileId)
        val value = encode(baseUrl, key)
        if (secrets.readSecret(id) != value) replace(id, value)
    }

    suspend fun saveEdits(
        previous: List<WxCustomApiProfile>,
        current: List<WxCustomApiProfile>,
        editedKeys: Map<String, String>,
        commitSettings: suspend () -> Unit = {},
    ) = mutex.withLock {
        val before = previous.associateBy { it.id }
        val after = current.associateBy { it.id }
        require(after.size == current.size)
        val changes = linkedMapOf<String, Pair<String?, String?>>()
        for (id in before.keys + after.keys) {
            val old = before[id]
            val next = after[id]
            if (old?.baseUrl == next?.baseUrl && id !in editedKeys) continue
            val secret = customApiSecretId(id)
            val key = secrets.readSecret(secret)
            val replacement = when {
                next == null -> null
                id in editedKeys -> encode(next.baseUrl, editedKeys.getValue(id))
                key == null || key.startsWith(PREFIX) -> key
                // Bind a legacy key before an endpoint change. An orphan cannot be claimed by id.
                old != null -> encode(old.baseUrl, key)
                else -> throw IllegalStateException("Unbound credential")
            }
            if (key != replacement) changes[secret] = key to replacement
        }
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            val applied = mutableListOf<String>()
            try {
                for ((id, change) in changes) {
                    applied.add(id)
                    replace(id, change.second)
                }
                commitSettings()
            } catch (failure: Throwable) {
                for (id in applied.asReversed()) {
                    runCatching { replace(id, changes.getValue(id).first) }.onFailure(failure::addSuppressed)
                }
                throw failure
            }
        }
    }

    companion object {
        // One store is accessed through both the settings UI and multiple service controllers.
        private val mutex = Mutex()

        /** A full override must not move the profile key, chat or model probe to another origin. */
        fun validEndpoint(baseUrl: String, vararg paths: String): Boolean {
            val base = baseUrl.trim()
            if (base.any { it.isISOControl() || it == '\\' }) return false
            val origin = base.toHttpUrlOrNull() ?: return false
            if (origin.username.isNotEmpty() || origin.password.isNotEmpty() ||
                origin.query != null || origin.fragment != null
            ) return false
            return paths.all { raw ->
                val path = raw.trim()
                if (path.startsWith("//") || path.any { it.isISOControl() || it == '\\' }) return@all false
                if ("://" !in path) return@all true
                val target = path.toHttpUrlOrNull() ?: return@all false
                target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port &&
                    target.username.isEmpty() && target.password.isEmpty() && target.fragment == null
            }
        }

        private const val PREFIX = "wechat-endpoint-v1\n"
    }
}

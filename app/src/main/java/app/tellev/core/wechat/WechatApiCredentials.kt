package app.tellev.core.wechat

import app.tellev.core.security.SecretStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keys stay in the device keystore. A copied profile id must not transfer a key to a new server. */
internal class WechatApiCredentials(private val secrets: SecretStore) {
    private val mutex = Mutex()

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

    suspend fun save(profileId: String, baseUrl: String, key: String) = mutex.withLock {
        require(profileId.isNotBlank())
        val id = customApiSecretId(profileId)
        val endpoint = baseUrl.trim().trimEnd('/')
        val normalized = key.trim()
        val bound = if (normalized.isEmpty()) null else {
            require(validEndpoint(endpoint))
            PREFIX + endpoint + "\n" + normalized
        }
        if (secrets.readSecret(id) == bound) return@withLock
        if (bound == null) secrets.deleteSecret(id) else secrets.putSecret(id, bound)
    }

    suspend fun saveEdits(
        previous: List<WxCustomApiProfile>,
        current: List<WxCustomApiProfile>,
        editedKeys: Map<String, String>,
    ) {
        for (profile in current) {
            val key = editedKeys[profile.id] ?: continue
            save(profile.id, profile.baseUrl, key)
        }
        for (removed in previous) {
            if (current.none { it.id == removed.id }) save(removed.id, "", "")
        }
    }

    companion object {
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

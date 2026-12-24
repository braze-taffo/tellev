package app.tellev.core.plugin

/**
 * activate(ctx) can itself request another on-demand service. The ordinary RPC hop list
 * starts after activation, so track these short-lived waits separately. A wait ends
 * on completion, failure or cancellation, including parallel lookups for one provider.
 */
internal class PluginActivation {
    var loading: (String) -> Boolean = { false }
    private val waiting = mutableMapOf<Pair<String, String>, Int>()

    suspend fun await(provider: String, caller: String, chain: List<String>, load: suspend () -> Unit) {
        val source = if (loading(caller)) caller else chain.lastOrNull(loading)
        if (source == null) return load()
        val edge = source to provider
        synchronized(waiting) {
            val previous = mutableMapOf(provider to source)
            val pending = ArrayDeque<String>()
            pending.add(provider)
            while (pending.isNotEmpty()) {
                val current = pending.removeFirst()
                if (current == source) {
                    val cycle = mutableListOf(source)
                    do {
                        cycle.add(previous.getValue(cycle.last()))
                    } while (cycle.last() != source)
                    throw PluginCircularDependencyException(cycle.reversed())
                }
                for ((from, to) in waiting.keys) {
                    if (from == current && to !in previous) {
                        previous[to] = current
                        pending.add(to)
                    }
                }
            }
            waiting[edge] = waiting.getOrDefault(edge, 0) + 1
        }
        try {
            load()
        } finally {
            synchronized(waiting) {
                val left = waiting.getValue(edge) - 1
                if (left == 0) waiting.remove(edge) else waiting[edge] = left
            }
        }
    }
}

package app.tellev.feature

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeout

/** Drain cancelled IO continuations before resetMain removes their target dispatcher. */
internal suspend fun ViewModelStore.clearAndJoin() {
    val lifetimes = keys().mapNotNull { key -> get(key)?.viewModelScope?.coroutineContext?.get(Job) }
    clear()
    withTimeout(10_000) { lifetimes.joinAll() }
}

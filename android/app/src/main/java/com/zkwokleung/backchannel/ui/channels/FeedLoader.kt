package com.zkwokleung.backchannel.ui.channels

import com.zkwokleung.backchannel.data.Feed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class FeedLoader<T>(
    private val scope: CoroutineScope,
    private val fetch: suspend (Feed<T>?, ((Feed<T>) -> Unit)?) -> Feed<T>,
) {
    val feed = MutableStateFlow<Feed<T>?>(null)
    val busy = MutableStateFlow(false)
    val failed = MutableStateFlow(false)
    private var started = false
    var appending = false
        private set

    fun open() {
        if (!started) load(initial = true)
    }

    fun retry() = load(more = appending)

    fun load(more: Boolean = false, initial: Boolean = false) {
        if (busy.value) return
        started = true
        appending = more
        busy.value = true
        failed.value = false
        scope.launch {
            try {
                val cached: ((Feed<T>) -> Unit)? = if (initial) ({ feed.value = it }) else null
                feed.value = fetch(feed.value.takeIf { more }, cached)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed.value = true
            } finally {
                busy.value = false
            }
        }
    }
}

package io.github.cascodombra.sumika.anime.tv

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * The life of the activity as Compose sees it. Compose stands still while the activity is not on screen, and so it
 * should; but while a television plays, the phone may be locked and the next episode must still follow. Only then
 * ([keep]) Compose is told that the screen is still there. Main thread only.
 */
internal class AwakeLifecycle(private val real: LifecycleOwner) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    init {
        all += this
        real.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) all -= this
            sync()
        })
    }

    private fun sync() {
        val state = real.lifecycle.currentState
        val shown = if (keep && state == Lifecycle.State.CREATED && registry.currentState >= Lifecycle.State.STARTED) Lifecycle.State.STARTED else state
        if (registry.currentState != shown) registry.currentState = shown
    }

    companion object {
        private val all = mutableSetOf<AwakeLifecycle>()

        var keep = false
            set(value) {
                field = value
                all.toList().forEach { it.sync() }
            }
    }
}

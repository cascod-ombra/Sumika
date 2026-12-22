package io.github.cascodombra.sumika.ui.common

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Shows the screen for [current] and keeps the screens for the other [alive] keys composed but asleep,
 * so going back to them costs no rebuild: they keep their state and scroll position, are not measured
 * or drawn, stop collecting flows (their lifecycle stays at CREATED) and do not receive Back presses.
 */
@Composable
fun <K : Any> KeepAliveHost(current: K, alive: List<K>, content: @Composable (K) -> Unit) {
    val holder = rememberSaveableStateHolder()
    val parent = LocalLifecycleOwner.current
    val backOwner = LocalOnBackPressedDispatcherOwner.current
    Box(Modifier.fillMaxSize()) {
        for (k in alive) key(k) {
            val active = k == current
            val owner = remember(parent) { CappedLifecycleOwner(parent.lifecycle).also { it.active = active } }
            DisposableEffect(owner) {
                owner.attach()
                onDispose { owner.detach() }
            }
            SideEffect { owner.active = active }
            val idle = remember(owner) { IdleBackOwner(owner) }
            val back = if (active) backOwner ?: idle else idle
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalOnBackPressedDispatcherOwner provides back) {
                Box(if (active) Modifier.fillMaxSize() else Modifier.asleep()) {
                    // Saved state needs a Bundle-friendly key: the key's text.
                    holder.SaveableStateProvider(k.toString()) { content(k) }
                }
            }
        }
    }
}

/** Takes no room and never measures its content: a sleeping screen costs no layout or drawing. */
internal fun Modifier.asleep(): Modifier = layout { _, _ -> layout(0, 0) {} }

/** Back presses on a sleeping screen go nowhere. */
private class IdleBackOwner(owner: LifecycleOwner) : OnBackPressedDispatcherOwner {
    override val onBackPressedDispatcher = OnBackPressedDispatcher()
    override val lifecycle: Lifecycle = owner.lifecycle
}

/** Follows the parent lifecycle while active; asleep it goes no further than CREATED. */
internal class CappedLifecycleOwner(private val parent: Lifecycle) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val observer = LifecycleEventObserver { _, _ -> sync() }

    var active: Boolean = true
        set(value) {
            if (field != value) { field = value; sync() }
        }

    fun attach() {
        parent.addObserver(observer)
        sync()
    }

    fun detach() {
        parent.removeObserver(observer)
        if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.DESTROYED
    }

    private fun sync() {
        val p = parent.currentState
        if (p == Lifecycle.State.DESTROYED) {
            if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.DESTROYED
            return
        }
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        registry.currentState = if (active) p else minOf(p, Lifecycle.State.CREATED)
    }
}

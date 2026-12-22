package io.github.cascodombra.sumika.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** How a page comes and goes. */
enum class PageMotion { /** From the right, as one level deeper. */ PUSH, /** Fades: a full-screen mode, not a level. */ FADE }

/** Fast at first, then it settles: the curve of a page pushed on iOS. */
private val Settle = CubicBezierEasing(0.2f, 0.85f, 0.25f, 1f)
private const val ENTER_MS = 320
private const val EXIT_MS = 240

/** Longest wait for a page to be built before it moves. Only a very slow phone, on the very first opening, gets near it. */
private const val READY_NS = 1_000_000_000L

/**
 * Shows the page for [value] over what is behind it, and takes it away when it becomes null.
 *
 * The page is built first, out of sight, and moves only once frames come in time: whatever it takes to build it
 * can never make the movement stutter. The movement itself only touches a graphics layer. A page already open
 * when this is first shown (rotation, app restored) is simply there. [onCovered] tells when the page hides
 * everything behind it; [haze] is what the glass over the page blurs. What is behind must be opaque.
 */
@Composable
fun <T : Any> PageHost(
    value: T?,
    haze: HazeState? = null,
    motion: PageMotion = PageMotion.PUSH,
    onCovered: (Boolean) -> Unit = {},
    content: @Composable (T) -> Unit,
) {
    var page by remember { mutableStateOf(value) }
    val shown = remember { Animatable(if (value != null) 1f else 0f) }
    // Built and drawn whole, but behind the opaque screen it will cover: off screen or transparent it would be drawn
    // another way, and the first real drawing (the blur of a cover, above all) is the slowest part.
    var preparing by remember { mutableStateOf(false) }
    if (value != null && page != value) {
        if (page == null) preparing = true
        page = value
    }
    val open = value != null
    // Already open when the host appears (rotation, unlock): there is no way in to wait for.
    var settled by remember { mutableStateOf(value != null) }
    LaunchedEffect(open) {
        if (open) {
            if (preparing) {
                val first = withFrameNanos { it }
                var previous = first
                var smooth = 0
                while (smooth < 3 && previous - first < READY_NS) {
                    val now = withFrameNanos { it }
                    smooth = if (now - previous < 25_000_000L) smooth + 1 else 0
                    previous = now
                }
                preparing = false
            }
            shown.animateTo(1f, tween(ENTER_MS, easing = Settle))
            settled = true
            onCovered(true)
        } else {
            onCovered(false)
            settled = false
            preparing = false
            shown.animateTo(0f, tween(EXIT_MS, easing = Settle))
            page = null
        }
    }
    val current = page ?: return
    // On its way out a page takes neither touches nor Back presses: its lifecycle stops at CREATED, like a sleeping screen.
    val parent = LocalLifecycleOwner.current
    val owner = remember(parent) { CappedLifecycleOwner(parent.lifecycle).also { it.active = open } }
    DisposableEffect(owner) {
        owner.attach()
        onDispose { owner.detach() }
    }
    SideEffect { owner.active = open }
    Box(
        Modifier.zIndex(if (preparing) -1f else 0f)
            .then(if (haze != null) Modifier.hazeSource(haze, zIndex = if (preparing) -1f else 0f) else Modifier)
            .fillMaxSize()
            .graphicsLayer {
                if (preparing) return@graphicsLayer
                if (motion == PageMotion.PUSH) translationX = ((1f - shown.value) * size.width).roundToInt().toFloat() else alpha = shown.value
            }
            // An open page keeps every touch, also where it has nothing to press: the screen behind is still there.
            .pointerInput(open && !preparing) {
                if (!open || preparing) awaitEachGesture { awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
            },
    ) {
        CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalPageShown provides (open && settled)) { content(current) }
    }
}

/**
 * False until a page covers the screen before it, and on its way out. What changes the whole
 * window (rotation, system bars) waits for it, or the screen before would change under the user's eyes.
 */
val LocalPageShown = compositionLocalOf { true }

/** A screen and the page opened from it: behind the page the screen keeps its place but is neither measured nor drawn. */
@Composable
fun <T : Any> PageStack(page: T?, pageContent: @Composable (T) -> Unit, screen: @Composable () -> Unit) {
    var covered by remember { mutableStateOf(page != null) }
    Box(Modifier.fillMaxSize()) {
        Box(if (covered) Modifier.asleep() else Modifier.fillMaxSize().background(SumikaColors.background)) { screen() }
        PageHost(page, onCovered = { covered = it }) { p ->
            Box(Modifier.fillMaxSize().background(SumikaColors.background)) { pageContent(p) }
        }
    }
}

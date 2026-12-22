package io.github.cascodombra.sumika.ui.reader

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Zoom of the long strip. The whole list is drawn enlarged; moving up and down stays the list's own scrolling (so a
 * chapter flows as usual also when zoomed), and only what the list cannot scroll, at its two ends, moves the drawing.
 */
@Stable
internal class StripZoom(private val list: LazyListState) : NestedScrollConnection {
    var scale by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set
    var size = IntSize.Zero
        set(value) { field = value; pan = clampPan(pan, scale, value) }
    private var moving: Job? = null

    val zoomed: Boolean get() = scale > 1f

    /** Changes the zoom keeping the point under [focus] (in the reader) where it is. */
    fun zoomTo(target: Float, focus: Offset) {
        val next = target.coerceIn(1f, MAX_ZOOM)
        pan = clampPan(zoomedPan(pan, scale, next, focus), next, size)
        scale = next
    }

    /** Moves the page by a finger's [delta]. */
    fun drag(delta: Offset) {
        if (!zoomed) return
        pan = clampPan(pan + Offset(delta.x, 0f), scale, size)
        scrollRest(delta.y - list.dispatchRawDelta(-delta.y / scale) * -scale)
    }

    /** What the list did not scroll, in reader pixels; returns the part used. */
    fun scrollRest(y: Float): Float {
        val before = pan.y
        pan = clampPan(pan + Offset(0f, y), scale, size)
        return pan.y - before
    }

    /** Goes on by what a jump of the list could not scroll ([rest], in list pixels), at the two ends of the chapter. */
    suspend fun finish(rest: Float) {
        if (!zoomed || abs(rest) < 1f) return
        var done = 0f
        animate(0f, -rest * scale, animationSpec = tween(220)) { v, _ -> scrollRest(v - done); done = v }
    }

    /** After going to a page: its start at the top of the reader. */
    fun toTop() { pan = clampPan(pan.copy(y = 0f), scale, size) }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (!zoomed || available.y == 0f) Offset.Zero else Offset(0f, scrollRest(available.y * scale) / scale)

    fun stop() { moving?.cancel() }

    fun toggle(scope: CoroutineScope, focus: Offset) = animateTo(scope, if (zoomed) 1f else DOUBLE_TAP_ZOOM, focus)

    fun animateTo(scope: CoroutineScope, target: Float, focus: Offset) {
        stop()
        moving = scope.launch { animate(scale, target, animationSpec = tween(220)) { v, _ -> zoomTo(v, focus) } }
    }

    fun flingX(scope: CoroutineScope, velocity: Float) {
        if (!zoomed || abs(velocity) < 200f) return
        stop()
        moving = scope.launch {
            AnimationState(pan.x, velocity).animateDecay(exponentialDecay(frictionMultiplier = 1.6f)) {
                pan = clampPan(Offset(value, pan.y), scale, size)
                if (pan.x != value) cancelAnimation()
            }
        }
    }

    companion object {
        const val MAX_ZOOM = 4f
        const val DOUBLE_TAP_ZOOM = 2f
    }
}

/** Where the drawing goes so that the point under [focus] stays still while the zoom passes [from] -> [to]. */
internal fun zoomedPan(pan: Offset, from: Float, to: Float, focus: Offset): Offset = focus - (focus - pan) * (to / from)

/** The enlarged drawing always fills the reader: no empty band at its sides. */
internal fun clampPan(pan: Offset, scale: Float, size: IntSize): Offset = Offset(
    pan.x.coerceIn((1f - scale) * size.width, 0f),
    pan.y.coerceIn((1f - scale) * size.height, 0f),
)

/** Two fingers zoom and move; one finger moves sideways while the list takes care of up and down. */
internal suspend fun PointerInputScope.detectStripZoom(zoom: StripZoom, scope: CoroutineScope) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    zoom.stop()
    val speed = VelocityTracker()
    var pinching = false
    var sideways = false
    var centre = down.position
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val fingers = event.changes.count { it.pressed }
        if (fingers == 0) break
        if (fingers > 1) pinching = true
        if (pinching) {
            // From the second finger on, until every finger is up, the list must not scroll by itself.
            if (fingers > 1) {
                centre = event.calculateCentroid(useCurrent = true)
                zoom.zoomTo(zoom.scale * event.calculateZoom(), centre)
            }
            zoom.drag(event.calculatePan())
            event.changes.forEach { it.consume() }
        } else if (zoom.zoomed) {
            val c = event.changes.first()
            speed.addPosition(c.uptimeMillis, c.position)
            if (!sideways && abs(c.position.x - down.position.x) > viewConfiguration.touchSlop) sideways = true
            if (sideways) zoom.drag(Offset(c.position.x - c.previousPosition.x, 0f))
        }
    }
    when {
        // Almost back to normal: normal.
        pinching && zoom.zoomed && zoom.scale < 1.08f -> zoom.animateTo(scope, 1f, centre)
        sideways && !pinching -> zoom.flingX(scope, speed.calculateVelocity().x)
    }
}

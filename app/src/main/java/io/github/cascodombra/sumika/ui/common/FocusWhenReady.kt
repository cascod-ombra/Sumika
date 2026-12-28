package io.github.cascodombra.sumika.ui.common

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester

/** About a second: longer than any page takes to slide away from over the field. */
private const val FOCUS_FRAMES = 60

/**
 * Gives the focus (and with it the keyboard) to a field that may not be on screen yet, trying once per frame.
 * A field that is not laid out refuses it, or throws when it was never attached.
 */
suspend fun focusWhenReady(field: FocusRequester) {
    repeat(FOCUS_FRAMES) {
        withFrameNanos { }
        if (runCatching { field.requestFocus() }.getOrDefault(false)) return
    }
}

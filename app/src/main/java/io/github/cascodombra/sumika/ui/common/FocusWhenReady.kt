package io.github.cascodombra.sumika.ui.common

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.SoftwareKeyboardController

/** About a second: longer than any page takes to slide away from over the field. */
private const val FOCUS_FRAMES = 60

/**
 * Gives the focus and the keyboard to a field that may not be on screen yet, trying once per frame.
 * A field that is not laid out refuses it, or throws when it was never attached. One that still has it from the last
 * visit does not bring the keyboard back by itself: it is asked for as well.
 */
suspend fun focusWhenReady(field: FocusRequester, keyboard: SoftwareKeyboardController?) {
    repeat(FOCUS_FRAMES) {
        withFrameNanos { }
        if (runCatching { field.requestFocus() }.getOrDefault(false)) {
            keyboard?.show()
            return
        }
    }
}

package io.github.cascodombra.sumika.designsystem.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.designsystem.theme.ThemeState

/*
 * Glass for things that float in their own window (dialogs, menus, sheets). A window cannot blur the app
 * under it by itself, so: on Android 12+ the system blurs what is behind the dialog; elsewhere the pane is
 * a tinted, almost opaque glass so text stays readable.
 */

/** Pane colour for dialogs, menus and sheets. */
val GlassPopup: Color
    get() = if (ThemeState.light) Color(0xF7FAFAFC) else Color(0xEE1E1E22)

val GlassPopupBorder: BorderStroke get() = BorderStroke(0.6.dp, GlassEdge)

val GlassPopupShape = RoundedCornerShape(24.dp)

/** Asks the system to blur the app behind the current dialog window (Android 12+); no-op elsewhere. */
@Composable
fun BlurBehindWindow(radiusDp: Int = 24) {
    val view = LocalView.current
    val density = view.resources.displayMetrics.density
    SideEffect {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@SideEffect
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.apply {
            blurBehindRadius = (radiusDp * density).toInt()
            dimAmount = 0.35f
        }
    }
}

/**
 * Dialog in glass, with the same slots as the Material one. [containerColor] is accepted so existing
 * calls keep compiling; the glass pane replaces it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    @Suppress("UNUSED_PARAMETER") containerColor: Color = Color.Unspecified,
    @Suppress("UNUSED_PARAMETER") titleContentColor: Color = Color.Unspecified,
) {
    BasicAlertDialog(onDismissRequest = onDismissRequest, modifier = modifier) {
        BlurBehindWindow()
        Surface(
            shape = GlassPopupShape,
            color = GlassPopup,
            border = GlassPopupBorder,
            shadowElevation = 12.dp,
            modifier = Modifier.widthIn(min = 280.dp, max = 560.dp),
        ) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp)) {
                if (title != null) {
                    CompositionLocalProvider(
                        LocalContentColor provides SumikaColors.textPrimary,
                        LocalTextStyle provides TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = SumikaColors.textPrimary),
                    ) { title() }
                    Spacer(Modifier.height(12.dp))
                }
                if (text != null) {
                    CompositionLocalProvider(
                        LocalContentColor provides SumikaColors.textSecondary,
                        LocalTextStyle provides TextStyle(fontSize = 14.sp, color = SumikaColors.textSecondary),
                    ) {
                        Column(Modifier.weight(1f, fill = false)) { text() }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}

/** Dark glass for the reader and player sheets, which stay dark in both themes. */
val GlassPopupDark: Color = Color(0xE01A1A1D)

/** Menus are popups and cannot blur what is under them: a denser pane keeps them readable. */
val GlassMenu: Color
    get() = if (ThemeState.light) Color(0xFFFAFAFC) else Color(0xFF242428)

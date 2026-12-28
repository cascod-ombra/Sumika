package io.github.cascodombra.sumika.designsystem.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.cascodombra.sumika.designsystem.theme.DarkColors
import io.github.cascodombra.sumika.designsystem.theme.LocalDarkPage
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
 * Glass for things that float in their own window. Menus read the page under them and blur it like the
 * tab bar does. Dialogs and sheets ask Android 12+ to blur the app behind the window; where the system
 * does not (older phones, battery saver) their pane is almost solid, so text stays readable.
 */

/** Whether Android is blurring behind windows right now. */
object WindowBlur {
    var on by mutableStateOf(false)
}

/** Keeps [WindowBlur] up to date: the user can turn blurs off, and the battery saver does it alone. */
@Composable
fun TrackWindowBlur() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val context = LocalContext.current
    DisposableEffect(context) {
        val wm = context.getSystemService(WindowManager::class.java)
        val listener = java.util.function.Consumer<Boolean> { WindowBlur.on = it }
        WindowBlur.on = wm.isCrossWindowBlurEnabled
        wm.addCrossWindowBlurEnabledListener(listener)
        onDispose { wm.removeCrossWindowBlurEnabledListener(listener) }
    }
}

/** Pane colour for dialogs and sheets. */
val GlassPopup: Color get() = if (WindowBlur.on) Glass.pane else Glass.paneSolid

/** Same, for the reader and player sheets, which stay dark in every theme. */
val GlassPopupDark: Color get() = if (WindowBlur.on) GlassDark.pane else GlassDark.paneSolid

val GlassPopupBorder: BorderStroke get() = BorderStroke(0.8.dp, Glass.rim)

val GlassPopupShape = RoundedCornerShape(26.dp)

/** Dims the app behind the current dialog window and, on Android 12+, asks the system to blur it. */
@Composable
fun BlurBehindWindow(radiusDp: Int = 48) {
    val view = LocalView.current
    val density = view.resources.displayMetrics.density
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        // Sheets draw no scrim of their own: without this flag the dim would be ignored.
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        // Without blur only the dim separates the pane from the page.
        val dim = if (ThemeState.light) 0.22f else 0.35f
        window.setDimAmount(if (WindowBlur.on) dim else dim + 0.14f)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@SideEffect
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.apply { blurBehindRadius = (radiusDp * density).toInt() }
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
    /** For dialogs with many fields: they shrink above the keyboard, so their buttons stay in reach. */
    aboveKeyboard: Boolean = false,
) {
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = if (aboveKeyboard) modifier.systemBarsPadding().imePadding().padding(vertical = 8.dp) else modifier,
        properties = DialogProperties(decorFitsSystemWindows = !aboveKeyboard),
    ) {
        BlurBehindWindow()
        CompositionLocalProvider(LocalGlassSource provides null) {
        Surface(
            shape = GlassPopupShape,
            color = GlassPopup,
            border = GlassPopupBorder,
            shadowElevation = 0.dp,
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
}

/** Menu in real glass: the page under it shows through, blurred. */
@Composable
fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val source = LocalGlassSource.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.sumikaGlass(source, MenuShape, elevation = 0.dp, blur = 32.dp, veil = Glass.menu),
        containerColor = Color.Transparent,
        shape = MenuShape,
        shadowElevation = if (ThemeState.light && source == null) 8.dp else 0.dp,
        tonalElevation = 0.dp,
        content = content,
    )
}

private val MenuShape = RoundedCornerShape(20.dp)

/** Bottom sheet in glass. [dark] is for the reader and the player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = LocalDarkPage.current,
    skipPartiallyExpanded: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (dark) GlassPopupDark else GlassPopup,
        contentColor = if (dark) DarkColors.textPrimary else SumikaColors.textPrimary,
        tonalElevation = 0.dp,
        scrimColor = Color.Transparent,
    ) {
        BlurBehindWindow()
        // A menu opened inside the sheet must not show the page behind the sheet.
        CompositionLocalProvider(LocalGlassSource provides null) { content() }
    }
}

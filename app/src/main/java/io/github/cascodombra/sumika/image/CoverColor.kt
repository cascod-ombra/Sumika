package io.github.cascodombra.sumika.image

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import io.github.cascodombra.sumika.designsystem.theme.tuneCoverColor
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Raised when the choice of the colour changes, so colours saved by older versions are worked out again. */
const val COVER_COLOR_VERSION = 2

private const val HUES = 36
private const val SPREAD = 2

/** Share of the cover a colour must fill to be its colour: a logo or a sticker is smaller than this. */
private const val MIN_SHARE = 0.06f

/**
 * The colour a cover is remembered by, or null when it has none (black and white, or almost).
 *
 * Neighbouring hues are counted together and the group that fills the most of the picture wins, strong
 * colours counting more than pale ones. Taking simply the most vivid colour, as before, let a small logo
 * decide for the whole cover. Skin counts little: nearly every cover has some and it says nothing.
 */
fun pickCoverColor(pixels: IntArray): Int? {
    if (pixels.isEmpty()) return null
    val weight = FloatArray(HUES)
    val count = IntArray(HUES)
    val red = FloatArray(HUES)
    val green = FloatArray(HUES)
    val blue = FloatArray(HUES)
    for (p in pixels) {
        val r = (p shr 16 and 0xFF) / 255f
        val g = (p shr 8 and 0xFF) / 255f
        val b = (p and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val d = max - minOf(r, g, b)
        // Greys, near blacks and near whites have a hue on paper but no colour to the eye.
        if (d < 0.12f || max < 0.18f) continue
        val hue = when (max) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val skin = hue in 8f..45f && max > 0.6f && d / max < 0.55f
        val w = d * if (skin) 0.25f else 1f
        val bin = (hue / 360f * HUES).toInt().coerceAtMost(HUES - 1)
        count[bin]++
        weight[bin] += w
        red[bin] += r * w
        green[bin] += g * w
        blue[bin] += b * w
    }
    fun around(bin: Int) = (bin - SPREAD..bin + SPREAD).map { (it + HUES) % HUES }
    val best = (0 until HUES).maxBy { bin ->
        // The centre of the group counts most, so the winner sits on the peak and not on its edge.
        around(bin).withIndex().sumOf { (i, n) -> (weight[n] * (1f - abs(i - SPREAD) * 0.25f)).toDouble() }
    }
    val group = around(best)
    if (group.sumOf { count[it] } < pixels.size * MIN_SHARE) return null
    val total = group.sumOf { weight[it].toDouble() }.toFloat()
    if (total <= 0f) return null
    fun mean(channel: FloatArray) = (group.sumOf { channel[it].toDouble() } / total * 255).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (mean(red) shl 16) or (mean(green) shl 8) or mean(blue)
}

/** Works out the colour of a cover once and hands it to [save]; a cover that did not load is tried again next time. */
@Composable
fun CoverColorEffect(cover: String?, stamp: Any?, done: Boolean, request: (Context) -> ImageRequest.Builder, save: suspend (Int?) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(cover, stamp, done) {
        if (done || cover.isNullOrBlank()) return@LaunchedEffect
        val result = SingletonImageLoader.get(context).execute(request(context).size(160).allowHardware(false).build())
        val image = (result as? SuccessResult)?.image ?: return@LaunchedEffect
        val color = withContext(Dispatchers.Default) {
            val bitmap = image.toBitmap()
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            pickCoverColor(pixels)?.let { tuneCoverColor(it) }
        }
        save(color?.toArgb())
    }
}

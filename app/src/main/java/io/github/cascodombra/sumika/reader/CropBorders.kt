package io.github.cascodombra.sumika.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import java.io.File
import kotlin.math.abs

/**
 * Toglie i margini bianchi o neri attorno alla pagina. Il colore del margine è quello degli
 * angoli; una riga o colonna è margine se quasi tutti i suoi pixel sono vicini a quel colore.
 * Non taglia mai più di un terzo per lato, così una pagina quasi vuota resta intera.
 */
object CropBorders {
    /**
     * Versione ritagliata di [page], salvata accanto all'originale e riusata. I margini si cercano su
     * una copia piccola; il ritaglio si fa sull'originale a piena risoluzione, così lo zoom resta
     * nitido. Se non c'è niente da tagliare torna l'originale.
     */
    fun croppedFile(page: File): File {
        val out = File(page.parentFile, page.name + ".crop")
        val none = File(page.parentFile, page.name + ".nocrop")
        if (out.length() > 0) return out
        if (none.exists()) return page
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(page.path, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return page
        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= 600) sample *= 2
        val small = BitmapFactory.decodeFile(page.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return page
        val r = findContent(small)
        val sw = small.width
        val shh = small.height
        val sx = w.toFloat() / sw
        val sy = h.toFloat() / shh
        small.recycle()
        if (r == null || (r[0] == 0 && r[1] == 0 && r[2] == sw && r[3] == shh)) {
            none.createNewFile()
            return page
        }
        val rect = Rect((r[0] * sx).toInt(), (r[1] * sy).toInt(), (r[2] * sx).toInt().coerceAtMost(w), (r[3] * sy).toInt().coerceAtMost(h))
        val decoder = (if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(page.path) else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(page.path, false))
            ?: return page
        val cropped = try { decoder.decodeRegion(rect, null) } finally { decoder.recycle() } ?: return page
        val tmp = File(page.parentFile, page.name + ".crop.part")
        tmp.outputStream().use { cropped.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        cropped.recycle()
        return if (tmp.renameTo(out)) out else page
    }

        private const val TOLERANCE = 40
        private const val MAX_NOISE = 0.01

        /** Riquadro del contenuto [left, top, right, bottom], o null se non c'è niente da tagliare. */
        fun findContent(b: Bitmap): IntArray? {
            val w = b.width
            val h = b.height
            if (w < 16 || h < 16) return null
            val corner = b.getPixel(0, 0)
            val cl = luminance(corner)
            // Solo margini chiari o scuri: su sfondi colorati non si taglia.
            if (cl in 60..195) return null
            val row = IntArray(w)
            val col = IntArray(h)
            fun rowIsBorder(y: Int): Boolean {
                b.getPixels(row, 0, w, 0, y, w, 1)
                return row.count { abs(luminance(it) - cl) > TOLERANCE } <= w * MAX_NOISE
            }
            fun colIsBorder(x: Int): Boolean {
                b.getPixels(col, 0, 1, x, 0, 1, h)
                return col.count { abs(luminance(it) - cl) > TOLERANCE } <= h * MAX_NOISE
            }
            var top = 0
            while (top < h / 3 && rowIsBorder(top)) top++
            var bottom = h
            while (bottom > h - h / 3 && rowIsBorder(bottom - 1)) bottom--
            var left = 0
            while (left < w / 3 && colIsBorder(left)) left++
            var right = w
            while (right > w - w / 3 && colIsBorder(right - 1)) right--
            if (right - left < w / 3 || bottom - top < h / 3) return null
            // Un piccolo respiro attorno al disegno.
            val pad = (minOf(w, h) * 0.01f).toInt()
            return intArrayOf(
                (left - pad).coerceAtLeast(0),
                (top - pad).coerceAtLeast(0),
                (right + pad).coerceAtMost(w),
                (bottom + pad).coerceAtMost(h),
            )
        }

        private fun luminance(c: Int): Int = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
}

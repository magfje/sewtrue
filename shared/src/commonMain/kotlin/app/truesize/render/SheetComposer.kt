package app.truesize.render

import app.truesize.paper.MM_PER_INCH
import app.truesize.paper.RectMm
import app.truesize.raster.ColorSpace
import app.truesize.raster.RasterDocumentWriter
import app.truesize.raster.RasterPageSpec
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Integer pixel rectangle, right/bottom exclusive. */
data class PxRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val isEmpty get() = width <= 0 || height <= 0
    fun intersect(o: PxRect) = PxRect(max(left, o.left), max(top, o.top), min(right, o.right), min(bottom, o.bottom))
}

/**
 * Turns a [SheetPlan] into pixels at an exact resolution, in horizontal bands so a 600 dpi A4 page never has to
 * sit in memory at once. Everything — page content, marks, text — goes through the same mm→pixel transform,
 * including the calibration correction, so 10 cm on the plan is 10 cm × correction on paper.
 */
class SheetComposer(private val source: DocumentSource) {

    fun sheetPixelSize(plan: SheetPlan, dpi: Int): Pair<Int, Int> {
        val ppm = dpi / MM_PER_INCH
        return (plan.sheet.width * ppm).roundToInt() to (plan.sheet.height * ppm).roundToInt()
    }

    /**
     * Calls [onBand] for consecutive bands covering the sheet. The pixel array is reused between calls.
     * Arguments: top row, number of rows, ARGB pixels (row-major, width = sheet width in px).
     */
    fun compose(plan: SheetPlan, dpi: Int, bandHeight: Int = 256, onBand: (top: Int, rows: Int, pixels: IntArray) -> Unit) {
        val (w, h) = sheetPixelSize(plan, dpi)
        val tf = Transform(plan, dpi)
        val plain = Transform(plan.copy(correction = app.truesize.calibration.Correction.NONE), dpi)
        val band = IntArray(w * min(bandHeight, h))
        var top = 0
        while (top < h) {
            val rows = min(bandHeight, h - top)
            band.fill(WHITE, 0, w * rows)
            val bandRect = PxRect(0, top, w, top + rows)
            for (p in plan.placements) drawPlacement(p, tf, bandRect, band, w)
            for (o in plan.overlays) drawOverlay(o, if (o is Overlay.Text && o.anchored) plain else tf, bandRect, band, w)
            onBand(top, rows, band)
            top += rows
        }
    }

    /** Renders the whole sheet into one buffer. Use only at low resolution (previews, blank checks). */
    fun renderFull(plan: SheetPlan, dpi: Int): IntArray {
        val (w, h) = sheetPixelSize(plan, dpi)
        val out = IntArray(w * h)
        compose(plan, dpi, bandHeight = max(1, h)) { top, rows, px -> px.copyInto(out, top * w, 0, rows * w) }
        return out
    }

    /** Encodes the sheet as one raster page. */
    fun writeRasterPage(
        plan: SheetPlan,
        dpi: Int,
        colorSpace: ColorSpace,
        mediaName: String,
        writer: RasterDocumentWriter,
        quality: Int = 4,
        totalPages: Int = 0,
    ) {
        val (w, h) = sheetPixelSize(plan, dpi)
        writer.beginPage(
            RasterPageSpec(
                widthPx = w,
                heightPx = h,
                dpi = dpi,
                colorSpace = colorSpace,
                pageWidthPt = (plan.sheet.width / MM_PER_INCH * 72).roundToInt(),
                pageHeightPt = (plan.sheet.height / MM_PER_INCH * 72).roundToInt(),
                mediaName = mediaName,
                quality = quality,
                totalPages = totalPages,
            ),
        )
        val line = ByteArray(w * colorSpace.bytesPerPixel)
        compose(plan, dpi) { _, rows, px ->
            for (r in 0 until rows) {
                PixelConvert.argbRowTo(px, r * w, w, colorSpace, line)
                writer.writeLine(line)
            }
        }
        writer.endPage()
    }

    // ------------------------------------------------------------------ geometry

    /** mm on the sheet -> device pixels, with calibration scaling around the sheet centre. */
    internal class Transform(plan: SheetPlan, dpi: Int) {
        val ppm = dpi / MM_PER_INCH
        val kx = plan.correction.scaleX
        val ky = plan.correction.scaleY
        val cx = plan.sheet.width / 2
        val cy = plan.sheet.height / 2
        fun x(mm: Double) = (cx + (mm - cx) * kx) * ppm
        fun y(mm: Double) = (cy + (mm - cy) * ky) * ppm
        fun rect(r: RectMm) = PxRect(
            x(r.left).roundToInt(), y(r.top).roundToInt(), x(r.right).roundToInt(), y(r.bottom).roundToInt(),
        )
    }

    private fun drawPlacement(p: Placement, tf: Transform, band: PxRect, out: IntArray, stride: Int) {
        val sw = p.source.width
        val sh = p.source.height
        val destRect = if (p.rotateClockwise) RectMm(p.destLeft, p.destTop, sh, sw) else RectMm(p.destLeft, p.destTop, sw, sh)
        val clipMm = p.clip.intersect(destRect)
        if (clipMm.isEmpty) return
        val r = tf.rect(clipMm).intersect(band)
        if (r.isEmpty) return
        if (!p.rotateClockwise) {
            val originX = tf.x(p.destLeft - p.source.left)
            val originY = tf.y(p.destTop - p.source.top)
            val px = source.render(p.pageIndex, r.width, r.height, tf.kx * tf.ppm, tf.ky * tf.ppm, originX - r.left, originY - r.top)
            for (row in 0 until r.height) {
                px.copyInto(out, (r.top - band.top + row) * stride + r.left, row * r.width, (row + 1) * r.width)
            }
        } else {
            // Render unrotated: buffer x runs along the source's u (sheet y), buffer y along source's v (sheet -x).
            val bw = r.height
            val bh = r.width
            val originU = tf.y(p.destTop - p.source.left) - r.top
            val originV = r.right - tf.x(p.destLeft + sh + p.source.top)
            val buf = source.render(p.pageIndex, bw, bh, tf.ky * tf.ppm, tf.kx * tf.ppm, originU, originV)
            for (y in r.top until r.bottom) {
                val i = y - r.top
                val rowBase = (y - band.top) * stride
                for (x in r.left until r.right) {
                    val j = r.right - 1 - x
                    out[rowBase + x] = buf[j * bw + i]
                }
            }
        }
    }

    private fun fill(out: IntArray, stride: Int, band: PxRect, rect: PxRect, color: Int) {
        val r = rect.intersect(band)
        if (r.isEmpty) return
        for (y in r.top until r.bottom) {
            val base = (y - band.top) * stride
            out.fill(color, base + r.left, base + r.right)
        }
    }

    /** Converts a mm rectangle into pixels, never thinner than one pixel. */
    private fun pxRect(tf: Transform, l: Double, t: Double, r: Double, b: Double): PxRect {
        var x0 = tf.x(l); var x1 = tf.x(r)
        var y0 = tf.y(t); var y1 = tf.y(b)
        if (x1 - x0 < 1) { val c = (x0 + x1) / 2; x0 = c - 0.5; x1 = c + 0.5 }
        if (y1 - y0 < 1) { val c = (y0 + y1) / 2; y0 = c - 0.5; y1 = c + 0.5 }
        return PxRect(floor(x0 + 0.5).toInt(), floor(y0 + 0.5).toInt(), floor(x1 + 0.5).toInt(), floor(y1 + 0.5).toInt())
    }

    private fun drawOverlay(o: Overlay, tf: Transform, band: PxRect, out: IntArray, stride: Int) {
        when (o) {
            is Overlay.Line -> {
                val half = o.thicknessMm / 2
                val horizontal = o.y1 == o.y2
                val start = if (horizontal) min(o.x1, o.x2) else min(o.y1, o.y2)
                val end = if (horizontal) max(o.x1, o.x2) else max(o.y1, o.y2)
                val segments = if (o.dashMm > 0) {
                    val list = ArrayList<Pair<Double, Double>>()
                    var s = start
                    while (s < end) { list.add(s to min(end, s + o.dashMm)); s += o.dashMm * 2 }
                    list
                } else listOf(start to end)
                for ((a, b) in segments) {
                    val rect = if (horizontal) pxRect(tf, a, o.y1 - half, b, o.y1 + half)
                    else pxRect(tf, o.x1 - half, a, o.x1 + half, b)
                    fill(out, stride, band, rect, o.color)
                }
            }
            is Overlay.Rect -> {
                val r = o.rect
                o.fill?.let { fill(out, stride, band, pxRect(tf, r.left, r.top, r.right, r.bottom), it) }
                if (o.strokeMm > 0) {
                    val s = o.strokeMm
                    fill(out, stride, band, pxRect(tf, r.left, r.top, r.right, r.top + s), o.color)
                    fill(out, stride, band, pxRect(tf, r.left, r.bottom - s, r.right, r.bottom), o.color)
                    fill(out, stride, band, pxRect(tf, r.left, r.top, r.left + s, r.bottom), o.color)
                    fill(out, stride, band, pxRect(tf, r.right - s, r.top, r.right, r.bottom), o.color)
                }
            }
            is Overlay.Text -> {
                val cell = o.heightMm / BlockFont.HEIGHT
                val totalW = BlockFont.widthMm(o.text, o.heightMm)
                val x0 = if (o.centered) o.x - totalW / 2 else o.x
                // Quick reject if the text is nowhere near this band.
                val top = tf.y(o.y); val bottom = tf.y(o.y + o.heightMm)
                if (bottom < band.top - 1 || top > band.bottom + 1) return
                o.text.forEachIndexed { ci, ch ->
                    val g = BlockFont.glyph(ch)
                    val gx = x0 + ci * BlockFont.ADVANCE * cell
                    for (row in 0 until BlockFont.HEIGHT) {
                        val line = g[row]
                        for (col in 0 until BlockFont.WIDTH) {
                            if (line[col] == '#') {
                                val l = gx + col * cell
                                val t = o.y + row * cell
                                fill(out, stride, band, pxRect(tf, l, t, l + cell, t + cell), o.color)
                            }
                        }
                    }
                }
            }
        }
    }
}

object PixelConvert {
    fun argbRowTo(px: IntArray, offset: Int, width: Int, cs: ColorSpace, out: ByteArray) {
        when (cs) {
            ColorSpace.SRGB -> {
                var o = 0
                for (i in offset until offset + width) {
                    val c = px[i]
                    out[o++] = (c shr 16).toByte(); out[o++] = (c shr 8).toByte(); out[o++] = c.toByte()
                }
            }
            ColorSpace.SGRAY -> {
                for (i in 0 until width) out[i] = luminance(px[offset + i]).toByte()
            }
        }
    }

    fun luminance(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (r * 299 + g * 587 + b * 114 + 500) / 1000
    }
}

/** Decides whether a tile has anything worth printing. */
object BlankDetector {
    /** Pixels lighter than this count as paper. Kept high so faint lines still count as content. */
    const val WHITE_THRESHOLD = 248

    fun isBlank(pixels: IntArray, threshold: Int = WHITE_THRESHOLD): Boolean = pixels.all { PixelConvert.luminance(it) >= threshold }

    /**
     * Renders only the source region of [placement] at low resolution and checks for ink.
     * 40 dpi keeps a hairline (0.25 pt) visible as a light grey pixel.
     */
    fun hasContent(source: DocumentSource, placement: Placement, dpi: Int = 40): Boolean {
        val ppm = dpi / MM_PER_INCH
        val w = max(1, ceil(placement.source.width * ppm).toInt())
        val h = max(1, ceil(placement.source.height * ppm).toInt())
        val px = source.render(placement.pageIndex, w, h, ppm, ppm, -placement.source.left * ppm, -placement.source.top * ppm)
        return !isBlank(px)
    }
}

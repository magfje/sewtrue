package app.truesize.render

import app.truesize.paper.SizeMm

/**
 * Something with pages we can draw at an exact physical size: a PDF (via PDFium) or an image.
 * Implemented per platform.
 */
interface DocumentSource {
    val pageCount: Int

    /** Physical page size (after the page's own /Rotate), in mm. */
    fun pageSize(index: Int): SizeMm

    /**
     * Renders page [index] into a [widthPx]×[heightPx] ARGB buffer (row-major, opaque).
     * The page's top-left corner lands at ([originX], [originY]) pixels (may be negative) and the page is
     * scaled by [pxPerMmX]/[pxPerMmY]. Pixels outside the page must be white.
     */
    fun render(index: Int, widthPx: Int, heightPx: Int, pxPerMmX: Double, pxPerMmY: Double, originX: Double, originY: Double): IntArray

    fun close() {}
}

/** A document with no pages; used for calibration sheets that are pure overlays. */
object EmptyDocument : DocumentSource {
    override val pageCount = 0
    override fun pageSize(index: Int) = SizeMm(0.0, 0.0)
    override fun render(index: Int, widthPx: Int, heightPx: Int, pxPerMmX: Double, pxPerMmY: Double, originX: Double, originY: Double) =
        IntArray(widthPx * heightPx) { WHITE }
}

const val WHITE = 0xFFFFFFFF.toInt()
const val BLACK = 0xFF000000.toInt()

package app.truesize.raster

/** Where encoded bytes go (a file on device, a buffer in tests). */
interface ByteSink {
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset)
    fun writeByte(b: Int) = write(byteArrayOf(b.toByte()))
}

class ByteArraySink(initial: Int = 4096) : ByteSink {
    private val b = app.truesize.pdf.ByteArrayBuilder(initial)
    override fun write(bytes: ByteArray, offset: Int, length: Int) = b.append(bytes, offset, length)
    override fun writeByte(b: Int) = this.b.appendByte(b)
    fun toByteArray() = b.toByteArray()
    val size get() = b.size
}

enum class ColorSpace(val bitsPerPixel: Int) {
    /** 8-bit grey, 0 = black, 255 = white. */
    SGRAY(8),
    /** 24-bit sRGB. */
    SRGB(24);

    val bytesPerPixel get() = bitsPerPixel / 8
}

/** Description of one raster page. */
data class RasterPageSpec(
    val widthPx: Int,
    val heightPx: Int,
    val dpi: Int,
    val colorSpace: ColorSpace,
    /** Physical page size in points (1/72 in), for the PWG header. */
    val pageWidthPt: Int,
    val pageHeightPt: Int,
    /** PWG self-describing media name, e.g. "iso_a4_210x297mm". */
    val mediaName: String,
    /** IPP print-quality: 3 draft, 4 normal, 5 high. */
    val quality: Int = 4,
    val totalPages: Int = 0,
) {
    val bytesPerLine get() = widthPx * colorSpace.bytesPerPixel
}

/** Writer for a raster document: pages are written line by line, top to bottom. */
interface RasterDocumentWriter {
    fun beginPage(spec: RasterPageSpec)
    fun writeLine(line: ByteArray)
    fun endPage()
    fun finish()
}

/**
 * The run-length scheme shared by CUPS/PWG raster and Apple raster (URF):
 *  - every line starts with a line-repeat byte (n => the line is used n+1 times),
 *  - then pixel runs: 0..127 => next pixel repeated (n+1) times; 129..255 => (257-n) literal pixels follow.
 * Counts are in pixels, not bytes. Up to 128 pixels per run and up to 256 identical lines per group.
 */
object PackBits {
    fun encodeLine(line: ByteArray, bytesPerPixel: Int, out: ByteSink) {
        val pixels = line.size / bytesPerPixel
        var i = 0
        while (i < pixels) {
            // Count repeats of pixel i.
            var run = 1
            while (i + run < pixels && run < 128 && samePixel(line, i, i + run, bytesPerPixel)) run++
            if (run >= 2 || i + 1 >= pixels) {
                out.writeByte(run - 1)
                out.write(line, i * bytesPerPixel, bytesPerPixel)
                i += run
            } else {
                // Literal run: until two equal neighbours start, max 128 pixels.
                val start = i
                var count = 1
                i++
                while (i < pixels && count < 128) {
                    if (i + 1 < pixels && samePixel(line, i, i + 1, bytesPerPixel)) break
                    count++
                    i++
                }
                if (count == 1) {
                    out.writeByte(0)
                } else {
                    out.writeByte(257 - count)
                }
                out.write(line, start * bytesPerPixel, count * bytesPerPixel)
            }
        }
    }

    private fun samePixel(b: ByteArray, p: Int, q: Int, bpp: Int): Boolean {
        val a = p * bpp
        val c = q * bpp
        for (k in 0 until bpp) if (b[a + k] != b[c + k]) return false
        return true
    }

    /** Decoder used by tests and by the fake printer. Returns [heightPx] lines. */
    fun decodePage(data: ByteArray, offset: Int, widthPx: Int, heightPx: Int, bytesPerPixel: Int): Pair<List<ByteArray>, Int> {
        val lines = ArrayList<ByteArray>(heightPx)
        var p = offset
        val lineBytes = widthPx * bytesPerPixel
        while (lines.size < heightPx) {
            val repeat = (data[p++].toInt() and 0xFF) + 1
            val line = ByteArray(lineBytes)
            var x = 0
            while (x < lineBytes) {
                val c = data[p++].toInt() and 0xFF
                when {
                    c == 128 -> {
                        // Fill the rest of the line with white.
                        for (k in x until lineBytes) line[k] = 0xFF.toByte()
                        x = lineBytes
                    }
                    c < 128 -> {
                        val n = c + 1
                        repeat(n) {
                            data.copyInto(line, x, p, p + bytesPerPixel)
                            x += bytesPerPixel
                        }
                        p += bytesPerPixel
                    }
                    else -> {
                        val n = 257 - c
                        data.copyInto(line, x, p, p + n * bytesPerPixel)
                        x += n * bytesPerPixel
                        p += n * bytesPerPixel
                    }
                }
            }
            repeat(repeat) { if (lines.size < heightPx) lines.add(line) }
        }
        return lines to p
    }
}

/** Groups identical consecutive lines and writes them with [PackBits]. */
private class LineRepeater(private val out: ByteSink, private val bytesPerPixel: Int) {
    private var pending: ByteArray? = null
    private var count = 0

    fun add(line: ByteArray) {
        val p = pending
        if (p != null && count < 256 && p.contentEquals(line)) {
            count++
            return
        }
        flush()
        pending = line.copyOf()
        count = 1
    }

    fun flush() {
        val p = pending ?: return
        out.writeByte(count - 1)
        PackBits.encodeLine(p, bytesPerPixel, out)
        pending = null
        count = 0
    }
}

private fun ByteSink.writeInt32(v: Int) {
    writeByte(v ushr 24); writeByte(v ushr 16); writeByte(v ushr 8); writeByte(v)
}

/**
 * PWG Raster (PWG 5102.4), the format IPP Everywhere printers must accept.
 * File: "RaS2" sync word, then for each page a 1796-byte header followed by compressed lines.
 */
class PwgRasterWriter(private val out: ByteSink) : RasterDocumentWriter {
    private var started = false
    private var spec: RasterPageSpec? = null
    private var repeater: LineRepeater? = null
    private var linesWritten = 0

    override fun beginPage(spec: RasterPageSpec) {
        if (!started) {
            out.write("RaS2".encodeToByteArray())
            started = true
        }
        out.write(header(spec))
        this.spec = spec
        repeater = LineRepeater(out, spec.colorSpace.bytesPerPixel)
        linesWritten = 0
    }

    override fun writeLine(line: ByteArray) {
        val s = spec ?: error("beginPage first")
        require(line.size == s.bytesPerLine) { "Line is ${line.size} bytes, expected ${s.bytesPerLine}" }
        repeater!!.add(line)
        linesWritten++
    }

    override fun endPage() {
        val s = spec ?: error("No page")
        check(linesWritten == s.heightPx) { "Wrote $linesWritten lines, page has ${s.heightPx}" }
        repeater!!.flush()
        spec = null
    }

    override fun finish() {
        if (!started) out.write("RaS2".encodeToByteArray())
    }

    companion object {
        const val HEADER_SIZE = 1796
        const val CSPACE_SGRAY = 18
        const val CSPACE_SRGB = 19

        fun header(s: RasterPageSpec): ByteArray {
            val h = ByteArray(HEADER_SIZE)
            fun putString(off: Int, v: String) { v.encodeToByteArray().copyInto(h, off, 0, minOf(v.length, 63)) }
            fun putInt(off: Int, v: Int) {
                h[off] = (v ushr 24).toByte(); h[off + 1] = (v ushr 16).toByte()
                h[off + 2] = (v ushr 8).toByte(); h[off + 3] = v.toByte()
            }
            putString(0, "PwgRaster")                // MediaClass
            putString(128, "stationery")              // MediaType
            putInt(276, s.dpi); putInt(280, s.dpi)    // HWResolution
            putInt(340, 1)                            // NumCopies
            putInt(352, s.pageWidthPt); putInt(356, s.pageHeightPt) // PageSize (points)
            putInt(372, s.widthPx)                    // cupsWidth
            putInt(376, s.heightPx)                   // cupsHeight
            putInt(384, 8)                            // cupsBitsPerColor
            putInt(388, s.colorSpace.bitsPerPixel)    // cupsBitsPerPixel
            putInt(392, s.bytesPerLine)               // cupsBytesPerLine
            putInt(396, 0)                            // cupsColorOrder: chunky
            putInt(400, if (s.colorSpace == ColorSpace.SRGB) CSPACE_SRGB else CSPACE_SGRAY)
            putInt(420, if (s.colorSpace == ColorSpace.SRGB) 3 else 1) // cupsNumColors
            putInt(452, s.totalPages)                 // cupsInteger[0] TotalPageCount
            putInt(456, 1)                            // cupsInteger[1] CrossFeedTransform
            putInt(460, 1)                            // cupsInteger[2] FeedTransform
            putInt(464, 0); putInt(468, 0)            // cupsInteger[3..4] ImageBoxLeft/Top
            putInt(472, s.widthPx)                    // cupsInteger[5] ImageBoxRight
            putInt(476, s.heightPx)                   // cupsInteger[6] ImageBoxBottom
            putInt(480, 0x00FFFFFF)                   // cupsInteger[7] AlternatePrimary (white)
            putInt(484, s.quality)                    // cupsInteger[8] PrintQuality
            putString(1732, s.mediaName)              // cupsPageSizeName
            return h
        }
    }
}

/**
 * Apple Raster / URF ("UNIRAST"), which AirPrint printers (including most Canon inkjets) accept.
 * File header: "UNIRAST\0" + page count (uint32 BE). Page header: 32 bytes. Same line compression as PWG.
 */
class UrfWriter(private val out: ByteSink, private val pageCount: Int) : RasterDocumentWriter {
    private var started = false
    private var spec: RasterPageSpec? = null
    private var repeater: LineRepeater? = null
    private var linesWritten = 0

    override fun beginPage(spec: RasterPageSpec) {
        if (!started) {
            writeFileHeader()
        }
        out.write(pageHeader(spec))
        this.spec = spec
        repeater = LineRepeater(out, spec.colorSpace.bytesPerPixel)
        linesWritten = 0
    }

    private fun writeFileHeader() {
        out.write("UNIRAST".encodeToByteArray())
        out.writeByte(0)
        out.writeInt32(pageCount)
        started = true
    }

    override fun writeLine(line: ByteArray) {
        val s = spec ?: error("beginPage first")
        require(line.size == s.bytesPerLine) { "Line is ${line.size} bytes, expected ${s.bytesPerLine}" }
        repeater!!.add(line)
        linesWritten++
    }

    override fun endPage() {
        val s = spec ?: error("No page")
        check(linesWritten == s.heightPx) { "Wrote $linesWritten lines, page has ${s.heightPx}" }
        repeater!!.flush()
        spec = null
    }

    override fun finish() {
        if (!started) writeFileHeader()
    }

    companion object {
        const val PAGE_HEADER_SIZE = 32
        const val COLOR_SRGB = 1
        const val COLOR_SGRAY = 4

        fun pageHeader(s: RasterPageSpec): ByteArray {
            val h = ByteArray(PAGE_HEADER_SIZE)
            fun putInt(off: Int, v: Int) {
                h[off] = (v ushr 24).toByte(); h[off + 1] = (v ushr 16).toByte()
                h[off + 2] = (v ushr 8).toByte(); h[off + 3] = v.toByte()
            }
            h[0] = s.colorSpace.bitsPerPixel.toByte()
            h[1] = (if (s.colorSpace == ColorSpace.SRGB) COLOR_SRGB else COLOR_SGRAY).toByte()
            h[2] = 1 // duplex: 1 = one-sided
            h[3] = s.quality.toByte()
            putInt(12, s.widthPx)
            putInt(16, s.heightPx)
            putInt(20, s.dpi)
            return h
        }
    }
}

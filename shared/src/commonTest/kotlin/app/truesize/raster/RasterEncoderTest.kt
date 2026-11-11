package app.truesize.raster

import app.truesize.hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class RasterEncoderTest {

    private fun encode(line: ByteArray, bpp: Int): ByteArray = ByteArraySink().also { PackBits.encodeLine(line, bpp, it) }.toByteArray()

    @Test
    fun packBitsRepeatsAndLiterals() {
        // 4 white, then 3 distinct, then 2 black: gray 8-bit.
        val line = byteArrayOf(-1, -1, -1, -1, 1, 2, 3, 0, 0)
        // 03 ff  (repeat 4)  | fe 01 02 03 (literal 3 = 257-254)  | 01 00 (repeat 2)
        assertEquals("03fffe01020301" + "00", encode(line, 1).hex())
    }

    @Test
    fun packBitsSinglePixelAndRgb() {
        assertEquals("00aa", encode(byteArrayOf(0xAA.toByte()), 1).hex())
        val rgb = byteArrayOf(1, 2, 3, 1, 2, 3, 9, 9, 9)
        // repeat 2 of (010203), then a single (090909)
        assertEquals("01010203" + "00090909", encode(rgb, 3).hex())
    }

    @Test
    fun packBitsLongRunsSplitAt128() {
        val line = ByteArray(300) { 7 }
        // 128 + 128 + 44
        assertEquals("7f07" + "7f07" + "2b07", encode(line, 1).hex())
        val noisy = ByteArray(200) { (it % 2 * 50 + it).toByte() }
        val enc = encode(noisy, 1)
        val (lines, _) = PackBits.decodePage(byteArrayOf(0) + enc, 0, 200, 1, 1)
        assertContentEquals(noisy, lines[0])
    }

    @Test
    fun randomRoundTrips() {
        val rnd = kotlin.random.Random(1234)
        repeat(50) {
            val w = rnd.nextInt(1, 400)
            val bpp = if (rnd.nextBoolean()) 1 else 3
            val line = ByteArray(w * bpp) { if (rnd.nextInt(4) == 0) rnd.nextInt(256).toByte() else 0x55 }
            val (lines, _) = PackBits.decodePage(byteArrayOf(0) + encode(line, bpp), 0, w, 1, bpp)
            assertContentEquals(line, lines[0])
        }
    }

    private fun spec(cs: ColorSpace) = RasterPageSpec(
        widthPx = 10, heightPx = 4, dpi = 300, colorSpace = cs,
        pageWidthPt = 595, pageHeightPt = 842, mediaName = "iso_a4_210x297mm", totalPages = 1,
    )

    private fun lines(cs: ColorSpace) = listOf(
        ByteArray(10 * cs.bytesPerPixel) { -1 },
        ByteArray(10 * cs.bytesPerPixel) { -1 },
        ByteArray(10 * cs.bytesPerPixel) { if (it % 3 == 0) 0 else -1 },
        ByteArray(10 * cs.bytesPerPixel) { 0 },
    )

    private fun readInt(b: ByteArray, off: Int) =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    @Test
    fun pwgHeaderFields() {
        val sink = ByteArraySink()
        val w = PwgRasterWriter(sink)
        w.beginPage(spec(ColorSpace.SRGB))
        lines(ColorSpace.SRGB).forEach(w::writeLine)
        w.endPage(); w.finish()
        val b = sink.toByteArray()
        assertEquals("RaS2", b.decodeToString(0, 4))
        val h = b.copyOfRange(4, 4 + PwgRasterWriter.HEADER_SIZE)
        assertEquals("PwgRaster", h.decodeToString(0, 9))
        assertEquals(300, readInt(h, 276)); assertEquals(300, readInt(h, 280))
        assertEquals(595, readInt(h, 352)); assertEquals(842, readInt(h, 356))
        assertEquals(10, readInt(h, 372)); assertEquals(4, readInt(h, 376))
        assertEquals(8, readInt(h, 384)); assertEquals(24, readInt(h, 388)); assertEquals(30, readInt(h, 392))
        assertEquals(PwgRasterWriter.CSPACE_SRGB, readInt(h, 400))
        assertEquals(3, readInt(h, 420))
        assertEquals(1, readInt(h, 452))
        assertEquals("iso_a4_210x297mm", h.decodeToString(1732, 1732 + 16))
        // Body: first two identical white lines must be merged with line-repeat byte 1.
        assertEquals(1, b[4 + PwgRasterWriter.HEADER_SIZE].toInt())
        val (decoded, end) = PackBits.decodePage(b, 4 + PwgRasterWriter.HEADER_SIZE, 10, 4, 3)
        assertEquals(b.size, end)
        decoded.zip(lines(ColorSpace.SRGB)).forEach { (a, e) -> assertContentEquals(e, a) }
    }

    @Test
    fun urfHeaders() {
        val sink = ByteArraySink()
        val w = UrfWriter(sink, pageCount = 2)
        repeat(2) {
            w.beginPage(spec(ColorSpace.SGRAY))
            lines(ColorSpace.SGRAY).forEach(w::writeLine)
            w.endPage()
        }
        w.finish()
        val b = sink.toByteArray()
        assertEquals("UNIRAST", b.decodeToString(0, 7)); assertEquals(0, b[7].toInt())
        assertEquals(2, readInt(b, 8))
        val h = b.copyOfRange(12, 44)
        assertEquals(8, h[0].toInt()); assertEquals(UrfWriter.COLOR_SGRAY, h[1].toInt())
        assertEquals(1, h[2].toInt()); assertEquals(4, h[3].toInt())
        assertEquals(10, readInt(h, 12)); assertEquals(4, readInt(h, 16)); assertEquals(300, readInt(h, 20))
        val (decoded, end) = PackBits.decodePage(b, 44, 10, 4, 1)
        decoded.zip(lines(ColorSpace.SGRAY)).forEach { (a, e) -> assertContentEquals(e, a) }
        // Second page header follows directly.
        assertEquals(8, b[end].toInt())
        assertEquals(10, readInt(b, end + 12))
    }
}

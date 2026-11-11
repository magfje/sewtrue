package app.truesize.layout

import app.truesize.calibration.Correction
import app.truesize.paper.Margins
import app.truesize.paper.PaperSize
import app.truesize.paper.RectMm
import app.truesize.paper.SizeMm
import app.truesize.render.BLACK
import app.truesize.render.BlankDetector
import app.truesize.render.DocumentSource
import app.truesize.render.Placement
import app.truesize.render.SheetComposer
import app.truesize.render.SheetKind
import app.truesize.render.SheetPlan
import app.truesize.render.WHITE
import app.truesize.raster.ByteArraySink
import app.truesize.raster.ColorSpace
import app.truesize.raster.PackBits
import app.truesize.raster.PwgRasterWriter
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pages whose content is black rectangles in mm, rendered exactly by pixel centre. */
class FakeSource(private val pages: List<Pair<SizeMm, List<RectMm>>>) : DocumentSource {
    override val pageCount get() = pages.size
    override fun pageSize(index: Int) = pages[index].first
    override fun render(index: Int, widthPx: Int, heightPx: Int, pxPerMmX: Double, pxPerMmY: Double, originX: Double, originY: Double): IntArray {
        val (size, rects) = pages[index]
        val out = IntArray(widthPx * heightPx) { WHITE }
        for (y in 0 until heightPx) for (x in 0 until widthPx) {
            val u = (x + 0.5 - originX) / pxPerMmX
            val v = (y + 0.5 - originY) / pxPerMmY
            if (u < 0 || v < 0 || u > size.width || v > size.height) continue
            if (rects.any { u >= it.left && u < it.right && v >= it.top && v < it.bottom }) out[y * widthPx + x] = BLACK
        }
        return out
    }
}

class LayoutTest {

    private fun inkBounds(px: IntArray, w: Int): IntArray? {
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1
        for (i in px.indices) if (px[i] == BLACK) {
            val x = i % w; val y = i / w
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        return if (maxX < 0) null else intArrayOf(minX, minY, maxX + 1, maxY + 1)
    }

    @Test
    fun exactSizePageKeepsMillimetres() {
        // 50 mm square at (20,30) on an A4 page, printed on A4 at 100 dpi.
        val src = FakeSource(listOf(SizeMm(210.0, 297.0) to listOf(RectMm(20.0, 30.0, 50.0, 50.0))))
        val plan = PrintPlanner.planPage(src, 0, PrintOptions(PaperSize.A4, Margins.TYPICAL))
        assertEquals(PageFit.EXACT, plan.fit)
        val composer = SheetComposer(src)
        val dpi = 254 // 10 px per mm
        val (w, _) = composer.sheetPixelSize(plan.sheets[0], dpi)
        assertEquals(2100, w)
        val b = inkBounds(composer.renderFull(plan.sheets[0], dpi), w)!!
        assertEquals(listOf(200, 300, 700, 800), b.toList())
    }

    @Test
    fun correctionScalesAroundCentre() {
        val src = FakeSource(listOf(SizeMm(100.0, 100.0) to listOf(RectMm(25.0, 25.0, 50.0, 50.0))))
        val sheet = SheetPlan(
            SizeMm(100.0, 100.0),
            listOf(Placement(0, RectMm(0.0, 0.0, 100.0, 100.0), 0.0, 0.0, RectMm(0.0, 0.0, 100.0, 100.0))),
            correction = Correction(1.04, 1.10),
        )
        val composer = SheetComposer(src)
        val b = inkBounds(composer.renderFull(sheet, 254), 1000)!!
        // Width 50 mm * 1.04 = 52 mm = 520 px centred at 500; height 55 mm = 550 px.
        assertEquals(listOf(240, 225, 760, 775), b.toList())
    }

    @Test
    fun landscapePageIsRotatedNotScaled() {
        // Landscape A4 with a 100×20 mm bar at the top-left.
        val src = FakeSource(listOf(SizeMm(297.0, 210.0) to listOf(RectMm(0.0, 0.0, 100.0, 20.0))))
        val plan = PrintPlanner.planPage(src, 0, PrintOptions(PaperSize.A4, Margins.TYPICAL))
        assertEquals(PageFit.ROTATED, plan.fit)
        val composer = SheetComposer(src)
        val dpi = 254
        val (w, h) = composer.sheetPixelSize(plan.sheets[0], dpi)
        val b = inkBounds(composer.renderFull(plan.sheets[0], dpi), w)!!
        // Clockwise: the page's top-left goes to the sheet's top-right; the bar becomes 20 wide × 100 tall.
        assertEquals(listOf(w - 200, 0, w, 1000), b.toList())
        assertEquals(2970, h)
    }

    @Test
    fun a4OnLetterIsCroppedAndCentred() {
        val src = FakeSource(listOf(SizeMm(210.0, 297.0) to listOf(RectMm(0.0, 0.0, 210.0, 297.0))))
        val plan = PrintPlanner.planPage(src, 0, PrintOptions(PaperSize.LETTER, Margins.TYPICAL))
        assertEquals(PageFit.CROPPED, plan.fit)
        assertTrue(abs(plan.cropY - (297 - 279.4) / 2) < 1e-9)
        assertEquals(0.0, plan.cropX)
        val composer = SheetComposer(src)
        val (w, _) = composer.sheetPixelSize(plan.sheets[0], 254)
        val b = inkBounds(composer.renderFull(plan.sheets[0], 254), w)!!
        // 210 mm wide centred on 215.9 mm: 2.95 mm .. 212.95 mm (half pixels round up).
        assertEquals(30, b[0]); assertEquals(2129, b[2]) // fake source excludes its exact right edge
    }

    @Test
    fun tilingA0OntoA4SkipsBlankTiles() {
        // A0 page with content only in the top-left quarter.
        val a0 = SizeMm(841.0, 1189.0)
        val src = FakeSource(listOf(a0 to listOf(RectMm(10.0, 10.0, 300.0, 400.0))))
        val opts = PrintOptions(PaperSize.A4, Margins.TYPICAL)
        val plan = PrintPlanner.planPage(src, 0, opts)
        assertEquals(PageFit.TILED, plan.fit)
        val grid = plan.grid!!
        // Content area 190 × 277 mm, step 180 × 267 → 5 columns, 5 rows.
        assertEquals(5, grid.cols)
        assertEquals(5, grid.rows)
        val printedTiles = plan.sheets.filter { it.kind == SheetKind.TILE }.map { it.label.substringBefore(" ") }
        // Content spans x 10..310 (cols 1-2) and y 10..410 (rows A-B).
        assertEquals(listOf("A1", "A2", "B1", "B2"), printedTiles)
        assertEquals(21, plan.skippedTiles)
        assertEquals(SheetKind.MAP, plan.sheets.first().kind)

        // Tiles cover the whole page with the configured overlap.
        val last = grid.tile(4, 4)
        assertTrue(abs(last.source.right - a0.width) < 1e-9)
        assertTrue(abs(last.source.bottom - a0.height) < 1e-9)
        val a1 = grid.tile(0, 0); val a2 = grid.tile(0, 1)
        assertEquals(10.0, a1.source.right - a2.source.left, 1e-9)
    }

    @Test
    fun tileContentLandsInPrintableArea() {
        val page = SizeMm(400.0, 300.0)
        // Content area is 190 mm wide (10 mm label margins), so column 2 starts at 190 - 10 overlap = 180 mm.
        val src = FakeSource(listOf(page to listOf(RectMm(180.0, 0.0, 30.0, 300.0))))
        val grid = TilePlanner.plan(0, page, PaperSize.A4, Margins.TYPICAL)
        val sheet = TilePlanner.sheetFor(grid, grid.tile(0, 1), "PAGE 1").copy(overlays = emptyList())
        val composer = SheetComposer(src)
        val b = inkBounds(composer.renderFull(sheet, 254), 2100)!!
        // The bar starts exactly at the left content edge (10 mm).
        assertEquals(100, b[0]); assertEquals(100, b[1])
        assertEquals(400, b[2])
    }

    @Test
    fun rowLabels() {
        assertEquals("A1", TilePlanner.label(0, 0))
        assertEquals("Z3", TilePlanner.label(25, 2))
        assertEquals("AA1", TilePlanner.label(26, 0))
    }

    @Test
    fun blankDetection() {
        assertTrue(BlankDetector.isBlank(IntArray(100) { WHITE }))
        assertTrue(BlankDetector.isBlank(IntArray(100) { 0xFFFAFAFA.toInt() }))
        assertTrue(!BlankDetector.isBlank(IntArray(100) { if (it == 50) 0xFFE0E0E0.toInt() else WHITE }))
        val src = FakeSource(listOf(SizeMm(100.0, 100.0) to listOf(RectMm(50.0, 50.0, 0.1, 40.0))))
        // A hairline (0.1 mm) still counts at 40 dpi? It covers part of a pixel; our fake renders by centre,
        // so check with a region containing the line at higher dpi.
        assertTrue(BlankDetector.hasContent(src, Placement(0, RectMm(40.0, 40.0, 20.0, 20.0), 0.0, 0.0, RectMm(0.0, 0.0, 20.0, 20.0)), dpi = 600))
        assertTrue(!BlankDetector.hasContent(src, Placement(0, RectMm(0.0, 0.0, 40.0, 40.0), 0.0, 0.0, RectMm(0.0, 0.0, 40.0, 40.0))))
    }

    @Test
    fun calibrationSheetLineIsExact() {
        val sheet = PrintPlanner.calibrationSheet(PaperSize.A4, imperial = false, correction = Correction.NONE)
        val composer = SheetComposer(FakeSource(emptyList()))
        val dpi = 254
        val px = composer.renderFull(sheet, dpi)
        // Horizontal line at y=45 mm: measure ink extent on that row.
        val row = 450
        val xs = (0 until 2100).filter { px[row * 2100 + it] != WHITE }
        // 150 mm between the end ticks' centres; the ticks themselves are 0.25 mm thick.
        assertTrue(abs((xs.last() - xs.first() + 1) - 1500) <= 3, "line is ${xs.last() - xs.first() + 1} px")
    }

    @Test
    fun rasterPageMatchesComposedPixels() {
        val src = FakeSource(listOf(SizeMm(20.0, 10.0) to listOf(RectMm(5.0, 2.0, 10.0, 6.0))))
        val sheet = SheetPlan(SizeMm(20.0, 10.0), listOf(Placement(0, RectMm(0.0, 0.0, 20.0, 10.0), 0.0, 0.0, RectMm(0.0, 0.0, 20.0, 10.0))))
        val sink = ByteArraySink()
        val writer = PwgRasterWriter(sink)
        SheetComposer(src).writeRasterPage(sheet, 254, ColorSpace.SGRAY, "custom", writer)
        writer.finish()
        val bytes = sink.toByteArray()
        val (lines, end) = PackBits.decodePage(bytes, 4 + PwgRasterWriter.HEADER_SIZE, 200, 100, 1)
        assertEquals(bytes.size, end)
        assertEquals(0, lines[50][100].toInt())
        assertEquals(-1, lines[10][10].toInt())
    }
}

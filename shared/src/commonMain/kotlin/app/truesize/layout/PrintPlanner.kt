package app.truesize.layout

import app.truesize.i18n.tr
import app.truesize.calibration.Correction
import app.truesize.paper.Margins
import app.truesize.paper.PaperSize
import app.truesize.paper.RectMm
import app.truesize.paper.SizeMm
import app.truesize.render.BlankDetector
import app.truesize.render.DocumentSource
import app.truesize.render.Overlay
import app.truesize.render.Placement
import app.truesize.render.SheetKind
import app.truesize.render.SheetPlan
import kotlin.math.max

enum class PageFit {
    /** Page and paper are the same size. */
    EXACT,
    /** Page is smaller than the paper: centred at 100%. */
    FITS,
    /** Landscape page on portrait paper: turned a quarter, still 100%. */
    ROTATED,
    /** Page a bit bigger than the paper (e.g. A4 file on Letter): centred at 100%, edges cut off. */
    CROPPED,
    /** Large page split over several sheets. */
    TILED,
}

data class PagePlan(
    val pageIndex: Int,
    val pageSize: SizeMm,
    val fit: PageFit,
    val sheets: List<SheetPlan>,
    /** For CROPPED: how much is cut off on each side (mm), horizontally and vertically. */
    val cropX: Double = 0.0,
    val cropY: Double = 0.0,
    val grid: TileGrid? = null,
    val skippedTiles: Int = 0,
)

data class PrintOptions(
    val paper: PaperSize,
    val margins: Margins,
    val correction: Correction = Correction.NONE,
    val overlapMm: Double = TilePlanner.DEFAULT_OVERLAP_MM,
    val skipBlankTiles: Boolean = true,
    val addAssemblyMap: Boolean = true,
)

object PrintPlanner {
    /** Pages up to this much larger than the paper are centred and cropped rather than tiled. */
    const val CROP_TOLERANCE = 1.12
    private const val FIT_TOLERANCE_MM = 1.0

    fun classify(page: SizeMm, paper: PaperSize): PageFit {
        val p = paper.size
        if (page.approxEquals(p, 1.5)) return PageFit.EXACT
        if (page.width <= p.width + FIT_TOLERANCE_MM && page.height <= p.height + FIT_TOLERANCE_MM) return PageFit.FITS
        if (page.height <= p.width + FIT_TOLERANCE_MM && page.width <= p.height + FIT_TOLERANCE_MM) return PageFit.ROTATED
        val normal = page.width <= p.width * CROP_TOLERANCE && page.height <= p.height * CROP_TOLERANCE
        val turned = page.height <= p.width * CROP_TOLERANCE && page.width <= p.height * CROP_TOLERANCE
        return if (normal || turned) PageFit.CROPPED else PageFit.TILED
    }

    fun planPage(source: DocumentSource, index: Int, options: PrintOptions, pageLabel: String = tr("PAGE {0}", index + 1)): PagePlan {
        val page = source.pageSize(index)
        val paper = options.paper
        val sheet = paper.size
        val full = RectMm(0.0, 0.0, sheet.width, sheet.height)
        val src = RectMm(0.0, 0.0, page.width, page.height)
        return when (val fit = classify(page, paper)) {
            PageFit.EXACT, PageFit.FITS -> {
                val placement = Placement(index, src, (sheet.width - page.width) / 2, (sheet.height - page.height) / 2, full)
                PagePlan(index, page, fit, listOf(SheetPlan(sheet, listOf(placement), correction = options.correction, label = tr("Page {0}", index + 1), sourcePage = index)))
            }
            PageFit.ROTATED -> {
                val placement = Placement(index, src, (sheet.width - page.height) / 2, (sheet.height - page.width) / 2, full, rotateClockwise = true)
                PagePlan(index, page, fit, listOf(SheetPlan(sheet, listOf(placement), correction = options.correction, label = tr("Page {0}", index + 1), sourcePage = index)))
            }
            PageFit.CROPPED -> {
                // Choose the orientation that loses the least.
                val lossNormal = max(0.0, page.width - sheet.width) + max(0.0, page.height - sheet.height)
                val lossTurned = max(0.0, page.height - sheet.width) + max(0.0, page.width - sheet.height)
                val turn = lossTurned + 0.5 < lossNormal
                val w = if (turn) page.height else page.width
                val h = if (turn) page.width else page.height
                val placement = Placement(index, src, (sheet.width - w) / 2, (sheet.height - h) / 2, full, rotateClockwise = turn)
                PagePlan(
                    index, page, fit,
                    listOf(SheetPlan(sheet, listOf(placement), correction = options.correction, label = tr("Page {0}", index + 1), sourcePage = index)),
                    cropX = max(0.0, (w - sheet.width) / 2),
                    cropY = max(0.0, (h - sheet.height) / 2),
                )
            }
            PageFit.TILED -> planTiles(source, index, page, options, pageLabel)
        }
    }

    private fun planTiles(source: DocumentSource, index: Int, page: SizeMm, options: PrintOptions, pageLabel: String): PagePlan {
        val grid = TilePlanner.plan(index, page, options.paper, options.margins, options.overlapMm)
        val sheets = ArrayList<SheetPlan>()
        val printed = HashSet<Pair<Int, Int>>()
        for (tile in grid.tiles) {
            val plan = TilePlanner.sheetFor(grid, tile, pageLabel)
            val keep = !options.skipBlankTiles || BlankDetector.hasContent(source, plan.placements.first())
            if (keep) {
                printed.add(tile.row to tile.col)
                sheets.add(plan.copy(correction = options.correction))
            }
        }
        if (options.addAssemblyMap && grid.count > 1) {
            sheets.add(0, TilePlanner.assemblyMap(grid, printed, pageLabel).copy(correction = options.correction))
        }
        return PagePlan(index, page, PageFit.TILED, sheets, grid = grid, skippedTiles = grid.count - printed.size)
    }

    fun planDocument(source: DocumentSource, pages: List<Int>, options: PrintOptions): List<PagePlan> =
        pages.filter { it in 0 until source.pageCount }.map { planPage(source, it, options) }

    /** Expected measurements on our own calibration sheet. */
    data class CalibrationTargets(val lineMm: Double, val squareMm: Double, val imperial: Boolean)

    fun calibrationTargets(imperial: Boolean) =
        if (imperial) CalibrationTargets(6 * 25.4, 2 * 25.4, true) else CalibrationTargets(150.0, 50.0, false)

    /**
     * Our own test sheet: a long line across, a long line down (with ticks) and a square.
     * Long lines make a 0.5% error visible with a normal ruler.
     */
    fun calibrationSheet(paper: PaperSize, imperial: Boolean, correction: Correction): SheetPlan {
        val t = calibrationTargets(imperial)
        val w = paper.widthMm
        val o = ArrayList<Overlay>()
        val unitLabel = if (imperial) tr("6 INCHES") else "15 CM"
        val sqLabel = if (imperial) tr("2 IN") else "5 CM"
        o.add(Overlay.Text(tr("TRUESIZE TEST SHEET"), w / 2, 14.0, 5.0, centered = true))
        o.add(Overlay.Text(tr("MEASURE THE LINES WITH A RULER"), w / 2, 22.0, 3.0, 0xFF555555.toInt(), centered = true))

        // Horizontal line with ticks.
        val hx = (w - t.lineMm) / 2
        val hy = 45.0
        o.add(Overlay.Line(hx, hy, hx + t.lineMm, hy, 0.4))
        val step = if (imperial) 25.4 / 2 else 10.0
        var x = 0.0
        var i = 0
        while (x <= t.lineMm + 0.01) {
            val major = if (imperial) i % 2 == 0 else i % 5 == 0
            o.add(Overlay.Line(hx + x, hy - (if (major) 4.0 else 2.5), hx + x, hy + (if (major) 4.0 else 2.5), 0.25))
            x += step; i++
        }
        o.add(Overlay.Text(tr("THIS LINE: {0}", unitLabel), w / 2, hy + 7.0, 3.5, centered = true))

        // Vertical line with ticks.
        val vx = 25.0
        val vy = 70.0
        o.add(Overlay.Line(vx, vy, vx, vy + t.lineMm, 0.4))
        var y = 0.0
        i = 0
        while (y <= t.lineMm + 0.01) {
            val major = if (imperial) i % 2 == 0 else i % 5 == 0
            o.add(Overlay.Line(vx - (if (major) 4.0 else 2.5), vy + y, vx + (if (major) 4.0 else 2.5), vy + y, 0.25))
            y += step; i++
        }
        o.add(Overlay.Text(tr("DOWN: {0}", unitLabel), vx + 7.0, vy + t.lineMm / 2, 3.5))

        // Square.
        val sx = w / 2 + 5.0
        val sy = 85.0
        o.add(Overlay.Rect(RectMm(sx, sy, t.squareMm, t.squareMm), 0.4))
        o.add(Overlay.Text(tr("{0} SQUARE", sqLabel), sx + t.squareMm / 2, sy + t.squareMm + 4.0, 3.5, centered = true))
        o.add(Overlay.Text(tr("MEASURE FROM THE OUTSIDE EDGES"), sx + t.squareMm / 2, sy + t.squareMm + 10.0, 2.5, 0xFF555555.toInt(), centered = true))
        return SheetPlan(paper.size, emptyList(), o, correction, SheetKind.CALIBRATION, tr("Test sheet"))
    }
}

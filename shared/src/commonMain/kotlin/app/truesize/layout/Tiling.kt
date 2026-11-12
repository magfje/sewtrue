package app.truesize.layout

import app.truesize.i18n.tr
import app.truesize.paper.Margins
import app.truesize.paper.PaperSize
import app.truesize.paper.RectMm
import app.truesize.paper.SizeMm
import app.truesize.render.BlockFont
import app.truesize.render.Overlay
import app.truesize.render.Placement
import app.truesize.render.SheetKind
import app.truesize.render.SheetPlan
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class Tile(
    val row: Int,
    val col: Int,
    /** Region of the source page on this tile (mm, page coordinates). */
    val source: RectMm,
) {
    val label: String get() = TilePlanner.label(row, col)
}

data class TileGrid(
    val pageIndex: Int,
    val pageSize: SizeMm,
    val paper: PaperSize,
    val rows: Int,
    val cols: Int,
    val tiles: List<Tile>,
    /** Printable area on each sheet where page content goes. */
    val contentArea: RectMm,
    val overlapMm: Double,
) {
    val count: Int get() = tiles.size
    fun tile(row: Int, col: Int) = tiles.first { it.row == row && it.col == col }
}

/**
 * Splits a large page (A0 copy-shop pattern, for example) into home-printer sheets with overlap,
 * alignment marks and labels. Content is never scaled: every tile is 100%.
 */
object TilePlanner {
    const val DEFAULT_OVERLAP_MM = 10.0
    /** Room kept for labels even on borderless paper. */
    const val MIN_MARGIN_MM = 10.0

    fun label(row: Int, col: Int): String = rowName(row) + (col + 1)

    fun rowName(row: Int): String {
        var r = row
        var s = ""
        do {
            s = ('A' + r % 26) + s
            r = r / 26 - 1
        } while (r >= 0)
        return s
    }

    fun contentArea(paper: PaperSize, margins: Margins): RectMm {
        val l = max(margins.left, MIN_MARGIN_MM)
        val r = max(margins.right, MIN_MARGIN_MM)
        val t = max(margins.top, MIN_MARGIN_MM)
        val b = max(margins.bottom, MIN_MARGIN_MM)
        return RectMm(l, t, paper.widthMm - l - r, paper.heightMm - t - b)
    }

    fun plan(pageIndex: Int, page: SizeMm, paper: PaperSize, margins: Margins, overlapMm: Double = DEFAULT_OVERLAP_MM): TileGrid {
        val area = contentArea(paper, margins)
        require(area.width > overlapMm * 2 && area.height > overlapMm * 2) { "Paper too small for tiling" }
        val stepX = area.width - overlapMm
        val stepY = area.height - overlapMm
        val cols = max(1, ceil((page.width - overlapMm) / stepX - 1e-9).toInt())
        val rows = max(1, ceil((page.height - overlapMm) / stepY - 1e-9).toInt())
        val tiles = ArrayList<Tile>()
        for (r in 0 until rows) for (c in 0 until cols) {
            val left = c * stepX
            val top = r * stepY
            val w = min(area.width, page.width - left)
            val h = min(area.height, page.height - top)
            tiles.add(Tile(r, c, RectMm(left, top, w, h)))
        }
        return TileGrid(pageIndex, page, paper, rows, cols, tiles, area, overlapMm)
    }

    /** Sheet for one tile: content plus overlap strips, alignment crosses and labels. */
    fun sheetFor(grid: TileGrid, tile: Tile, pageLabel: String): SheetPlan {
        val a = grid.contentArea
        val o = grid.overlapMm
        val overlays = ArrayList<Overlay>()
        val grey = 0xFF8A8A8A.toInt()
        val light = 0xFFBDBDBD.toInt()
        val contentRight = a.left + tile.source.width
        val contentBottom = a.top + tile.source.height
        val hasRight = tile.col < grid.cols - 1
        val hasBelow = tile.row < grid.rows - 1
        val hasLeft = tile.col > 0
        val hasAbove = tile.row > 0

        // Outline of the content on this sheet (thin, light): helps trimming.
        overlays.add(Overlay.Rect(RectMm(a.left, a.top, tile.source.width, tile.source.height), 0.15, light))

        // Where the next tile's content starts: dashed line + "overlap" note.
        if (hasRight) {
            val x = contentRight - o
            overlays.add(Overlay.Line(x, a.top, x, contentBottom, 0.25, grey, dashMm = 3.0))
        }
        if (hasBelow) {
            val y = contentBottom - o
            overlays.add(Overlay.Line(a.left, y, contentRight, y, 0.25, grey, dashMm = 3.0))
        }
        // Where this tile's own unique area begins (matches the previous tile's dashed line).
        val startX = a.left + if (hasLeft) o else 0.0
        val startY = a.top + if (hasAbove) o else 0.0
        val endX = if (hasRight) contentRight - o else contentRight
        val endY = if (hasBelow) contentBottom - o else contentBottom
        // Alignment crosses at the corners of the unique area.
        for (cx in listOf(startX, endX)) for (cy in listOf(startY, endY)) {
            overlays.add(Overlay.Line(cx - 4, cy, cx + 4, cy, 0.3))
            overlays.add(Overlay.Line(cx, cy - 4, cx, cy + 4, 0.3))
        }

        // Labels in the margins (outside the pattern).
        val textH = 3.2
        val topY = max(5.0, a.top - textH - 1.2)
        overlays.add(Overlay.Text("${tile.label}  $pageLabel", a.left, topY, textH, anchored = true))
        val neighbours = buildList {
            if (hasAbove) add(tr("UP: {0}", label(tile.row - 1, tile.col)))
            if (hasLeft) add(tr("LEFT: {0}", label(tile.row, tile.col - 1)))
            if (hasRight) add(tr("RIGHT: {0}", label(tile.row, tile.col + 1)))
            if (hasBelow) add(tr("DOWN: {0}", label(tile.row + 1, tile.col)))
        }.joinToString("  ")
        val bottomY = min(grid.paper.heightMm - 6.0 - textH * 0.8, a.bottom + 1.2)
        overlays.add(Overlay.Text(neighbours, a.left, bottomY, textH * 0.8, grey, anchored = true))
        val placement = Placement(
            pageIndex = grid.pageIndex,
            source = tile.source,
            destLeft = a.left,
            destTop = a.top,
            clip = RectMm(a.left, a.top, tile.source.width, tile.source.height),
        )
        return SheetPlan(
            sheet = grid.paper.size,
            placements = listOf(placement),
            overlays = overlays,
            kind = SheetKind.TILE,
            label = "${tile.label} · $pageLabel",
            sourcePage = grid.pageIndex,
        )
    }

    /** An overview sheet showing how tiles fit together; [printed] tells which tiles were printed. */
    fun assemblyMap(grid: TileGrid, printed: Set<Pair<Int, Int>>, pageLabel: String): SheetPlan {
        val paper = grid.paper
        val overlays = ArrayList<Overlay>()
        overlays.add(Overlay.Text(tr("HOW TO PUT {0} TOGETHER", pageLabel), paper.widthMm / 2, 15.0, 5.0, centered = true))
        overlays.add(Overlay.Text(tr("LINE UP THE CROSSES. TAPE ALONG THE DASHED LINES."), paper.widthMm / 2, 24.0, 3.0, 0xFF555555.toInt(), centered = true))
        overlays.add(Overlay.Text(tr("GREY SQUARES WERE EMPTY AND NOT PRINTED."), paper.widthMm / 2, 30.0, 3.0, 0xFF555555.toInt(), centered = true))
        val box = RectMm(15.0, 40.0, paper.widthMm - 30.0, paper.heightMm - 60.0)
        val unit = min(box.width / grid.pageSize.width, box.height / grid.pageSize.height)
        val mapW = grid.pageSize.width * unit
        val mapH = grid.pageSize.height * unit
        val left = box.left + (box.width - mapW) / 2
        val top = box.top
        val stepX = grid.contentArea.width - grid.overlapMm
        val stepY = grid.contentArea.height - grid.overlapMm
        overlays.add(Overlay.Rect(RectMm(left, top, mapW, mapH), 0.6))
        for (t in grid.tiles) {
            val x = left + t.col * stepX * unit
            val y = top + t.row * stepY * unit
            val w = (if (t.col < grid.cols - 1) stepX else t.source.width) * unit
            val h = (if (t.row < grid.rows - 1) stepY else t.source.height) * unit
            val isPrinted = (t.row to t.col) in printed
            overlays.add(Overlay.Rect(RectMm(x, y, w, h), 0.35, fill = if (isPrinted) null else 0xFFDDDDDD.toInt()))
            val th = min(8.0, min(w, h) / 3)
            if (th >= 1.5) {
                overlays.add(Overlay.Text(t.label, x + w / 2, y + h / 2 - th / 2, th, if (isPrinted) 0xFF000000.toInt() else 0xFF9E9E9E.toInt(), centered = true))
            }
        }
        val printedCount = printed.size
        val summary = tr("{0} SHEETS TO PRINT, {1} EMPTY ONES SKIPPED", printedCount, grid.count - printedCount)
        overlays.add(Overlay.Text(summary, paper.widthMm / 2, min(paper.heightMm - 14.0, top + mapH + 8.0), 3.0, centered = true))
        return SheetPlan(paper.size, emptyList(), overlays, kind = SheetKind.MAP, label = tr("Map for {0}", pageLabel.lowercase().replaceFirstChar { it.uppercase() }), sourcePage = grid.pageIndex)
    }

    /** Width check used by the text layout above (exposed for tests). */
    fun fits(text: String, heightMm: Double, widthMm: Double) = BlockFont.widthMm(text, heightMm) <= widthMm
}

package app.truesize.render

import app.truesize.calibration.Correction
import app.truesize.paper.RectMm
import app.truesize.paper.SizeMm

/**
 * Places a region of a source page onto the sheet.
 * Source coordinates are mm from the page's top-left; sheet coordinates are mm from the sheet's top-left.
 */
data class Placement(
    val pageIndex: Int,
    /** Region of the source page to show. */
    val source: RectMm,
    /** Where the region's top-left corner goes on the sheet (before rotation is considered). */
    val destLeft: Double,
    val destTop: Double,
    /** Clip on the sheet; content outside is not drawn. */
    val clip: RectMm,
    /**
     * Rotate the region 90° clockwise. The rotated region occupies source.height × source.width on the sheet,
     * with its top-left at (destLeft, destTop).
     */
    val rotateClockwise: Boolean = false,
)

/** Simple vector marks drawn on top, in sheet mm. */
sealed class Overlay {
    abstract val color: Int

    /** Axis-aligned line (horizontal or vertical). */
    data class Line(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val thicknessMm: Double, override val color: Int = BLACK, val dashMm: Double = 0.0) : Overlay()
    data class Rect(val rect: RectMm, val strokeMm: Double, override val color: Int = BLACK, val fill: Int? = null) : Overlay()
    /**
     * Text with the built-in block font. [heightMm] is the capital-letter height.
     * [anchored] text ignores the calibration correction: labels in the margins must stay on the paper, while
     * everything that is measured against the pattern (lines, crosses) is corrected with it.
     */
    data class Text(val text: String, val x: Double, val y: Double, val heightMm: Double, override val color: Int = BLACK, val centered: Boolean = false, val anchored: Boolean = false) : Overlay()
}

enum class SheetKind { PAGE, TILE, MAP, CALIBRATION }

/** Everything needed to draw one physical sheet. */
data class SheetPlan(
    val sheet: SizeMm,
    val placements: List<Placement>,
    val overlays: List<Overlay> = emptyList(),
    /** Calibration: scales the whole drawing around the sheet's centre. */
    val correction: Correction = Correction.NONE,
    val kind: SheetKind = SheetKind.PAGE,
    /** Short label for the UI, e.g. "Page 3" or "Tile B2 of page 1". */
    val label: String = "",
    /** Source page this sheet belongs to (-1 for the map / calibration sheet). */
    val sourcePage: Int = -1,
)

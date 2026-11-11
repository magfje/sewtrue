package app.truesize.paper

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

@Serializable
data class SizeMm(val width: Double, val height: Double) {
    val isLandscape: Boolean get() = width > height
    fun rotated() = SizeMm(height, width)
    fun approxEquals(other: SizeMm, toleranceMm: Double = 1.5) =
        abs(width - other.width) <= toleranceMm && abs(height - other.height) <= toleranceMm

    companion object {
        fun fromPoints(wPt: Double, hPt: Double) = SizeMm(wPt * MM_PER_PT, hPt * MM_PER_PT)
    }
}

const val MM_PER_INCH = 25.4
const val MM_PER_PT = 25.4 / 72.0

data class RectMm(val left: Double, val top: Double, val width: Double, val height: Double) {
    val right: Double get() = left + width
    val bottom: Double get() = top + height
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun intersect(o: RectMm): RectMm {
        val l = max(left, o.left)
        val t = max(top, o.top)
        val r = min(right, o.right)
        val b = min(bottom, o.bottom)
        return RectMm(l, t, max(0.0, r - l), max(0.0, b - t))
    }
}

/** Unprintable margins in mm. All zeros means borderless. */
@Serializable
data class Margins(val top: Double, val bottom: Double, val left: Double, val right: Double) {
    val isBorderless: Boolean get() = top == 0.0 && bottom == 0.0 && left == 0.0 && right == 0.0

    companion object {
        val NONE = Margins(0.0, 0.0, 0.0, 0.0)
        /** Typical inkjet margins if the printer does not tell us (Canon PIXMA: ~3–5 mm). */
        val TYPICAL = Margins(5.0, 5.0, 3.4, 3.4)
    }
}

/**
 * A paper size. [pwgName] is the PWG 5101.1 self-describing media name used over the network
 * (for example "iso_a4_210x297mm").
 */
@Serializable
data class PaperSize(val id: String, val displayName: String, val widthMm: Double, val heightMm: Double, val pwgName: String) {
    val size: SizeMm get() = SizeMm(widthMm, heightMm)

    /** Hundredths of a millimetre, as IPP media-size wants. */
    val ippX: Int get() = (widthMm * 100).roundToInt()
    val ippY: Int get() = (heightMm * 100).roundToInt()

    companion object {
        val A4 = PaperSize("a4", "A4", 210.0, 297.0, "iso_a4_210x297mm")
        val LETTER = PaperSize("letter", "US Letter", 215.9, 279.4, "na_letter_8.5x11in")
        val LEGAL = PaperSize("legal", "US Legal", 215.9, 355.6, "na_legal_8.5x14in")
        val A3 = PaperSize("a3", "A3", 297.0, 420.0, "iso_a3_297x420mm")
        val A5 = PaperSize("a5", "A5", 148.0, 210.0, "iso_a5_148x210mm")
        val TABLOID = PaperSize("tabloid", "Tabloid (11×17 in)", 279.4, 431.8, "na_ledger_11x17in")
        val A2 = PaperSize("a2", "A2", 420.0, 594.0, "iso_a2_420x594mm")
        val A1 = PaperSize("a1", "A1", 594.0, 841.0, "iso_a1_594x841mm")
        val A0 = PaperSize("a0", "A0", 841.0, 1189.0, "iso_a0_841x1189mm")

        /** Papers people choose to print on at home. */
        val HOME = listOf(A4, LETTER, LEGAL, A3, TABLOID, A5)
        val ALL = HOME + listOf(A2, A1, A0)

        fun byId(id: String): PaperSize? = ALL.firstOrNull { it.id == id }

        /** Find the named size closest to these dimensions (any orientation), within [toleranceMm]. */
        fun match(size: SizeMm, toleranceMm: Double = 2.0): PaperSize? = ALL.firstOrNull {
            it.size.approxEquals(size, toleranceMm) || it.size.approxEquals(size.rotated(), toleranceMm)
        }

        /** Parse a PWG self-describing media name like "na_letter_8.5x11in" or "iso_a4_210x297mm". */
        fun fromPwgName(name: String): PaperSize? {
            ALL.firstOrNull { it.pwgName == name }?.let { return it }
            val dims = parsePwgDimensions(name) ?: return null
            ALL.firstOrNull { it.size.approxEquals(dims, 0.6) }?.let { return it }
            val parts = name.split('_')
            val label = if (parts.size >= 3) parts[1].replace('-', ' ') else name
            return PaperSize("pwg:$name", label, dims.width, dims.height, name)
        }

        fun parsePwgDimensions(name: String): SizeMm? {
            val last = name.substringAfterLast('_')
            val unitMm = when {
                last.endsWith("mm") -> 1.0
                last.endsWith("in") -> MM_PER_INCH
                else -> return null
            }
            val nums = last.dropLast(2).split('x')
            if (nums.size != 2) return null
            val w = nums[0].toDoubleOrNull() ?: return null
            val h = nums[1].toDoubleOrNull() ?: return null
            return SizeMm(w * unitMm, h * unitMm)
        }
    }
}

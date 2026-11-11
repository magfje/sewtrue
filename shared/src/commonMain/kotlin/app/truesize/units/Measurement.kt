package app.truesize.units

import kotlin.math.abs
import kotlin.math.roundToInt

/** Units a person can type a measurement in. */
enum class LengthUnit(val label: String, val mmPerUnit: Double) {
    CM("cm", 10.0),
    MM("mm", 1.0),
    INCH("in", 25.4);

    fun toMm(value: Double): Double = value * mmPerUnit
    fun fromMm(mm: Double): Double = mm / mmPerUnit
}

/** A parsed measurement. [unit] is non-null only if the text contained an explicit unit. */
data class ParsedLength(val value: Double, val unit: LengthUnit?) {
    fun toMm(defaultUnit: LengthUnit): Double = (unit ?: defaultUnit).toMm(value)
}

/**
 * Parses what people actually type when measuring with a ruler or tape:
 *  "5", "5.2", "5,2" (comma decimal), "2 1/8", "2-1/8", "2⅛", "1/16", "15 cm", "2\"", "6 in", "150mm".
 */
object MeasurementParser {
    private val vulgarFractions = mapOf(
        '½' to 0.5, '⅓' to 1.0 / 3, '⅔' to 2.0 / 3, '¼' to 0.25, '¾' to 0.75,
        '⅕' to 0.2, '⅖' to 0.4, '⅗' to 0.6, '⅘' to 0.8, '⅙' to 1.0 / 6, '⅚' to 5.0 / 6,
        '⅛' to 0.125, '⅜' to 0.375, '⅝' to 0.625, '⅞' to 0.875,
    )

    private val unitSuffixes = listOf(
        "millimeters" to LengthUnit.MM, "millimetres" to LengthUnit.MM, "mm" to LengthUnit.MM,
        "centimeters" to LengthUnit.CM, "centimetres" to LengthUnit.CM, "cm" to LengthUnit.CM,
        "inches" to LengthUnit.INCH, "inch" to LengthUnit.INCH, "in" to LengthUnit.INCH,
        "\"" to LengthUnit.INCH, "”" to LengthUnit.INCH, "″" to LengthUnit.INCH,
    )

    fun parse(input: String): ParsedLength? {
        var text = input.trim().lowercase()
        if (text.isEmpty() || text.startsWith("-")) return null
        var unit: LengthUnit? = null
        for ((suffix, u) in unitSuffixes) {
            if (text.endsWith(suffix)) {
                unit = u
                text = text.removeSuffix(suffix).trim()
                break
            }
        }
        // Normalise the fraction slash and unicode vulgar fractions ("2⅛" -> "2 1/8"-ish value).
        text = text.replace('⁄', '/').replace('∕', '/')
        var vulgar = 0.0
        val lastChar = text.lastOrNull()
        if (lastChar != null && lastChar in vulgarFractions) {
            vulgar = vulgarFractions.getValue(lastChar)
            text = text.dropLast(1).trim().trimEnd('-').trim()
            if (text.isEmpty()) return ParsedLength(vulgar, unit)
        }
        val value = parseNumberWithFraction(text) ?: return null
        if (vulgar != 0.0 && text.contains('/')) return null
        val total = value + vulgar
        if (total.isNaN() || total.isInfinite() || total < 0) return null
        return ParsedLength(total, unit)
    }

    private fun parseNumberWithFraction(text: String): Double? {
        // "a b/c", "a-b/c", "b/c", "a"
        val parts = text.split(' ', '-').filter { it.isNotEmpty() }
        return when (parts.size) {
            1 -> if (parts[0].contains('/')) parseFraction(parts[0]) else parseDecimal(parts[0])
            2 -> {
                val whole = parseDecimal(parts[0]) ?: return null
                if (parts[0].contains('.') || parts[0].contains(',')) return null
                val frac = parseFraction(parts[1]) ?: return null
                if (frac >= 1.0) return null
                whole + frac
            }
            else -> null
        }
    }

    private fun parseFraction(text: String): Double? {
        val p = text.split('/')
        if (p.size != 2) return null
        val num = p[0].toIntOrNull() ?: return null
        val den = p[1].toIntOrNull() ?: return null
        if (den <= 0 || num < 0) return null
        return num.toDouble() / den
    }

    private fun parseDecimal(text: String): Double? {
        if (text.isEmpty()) return null
        if (!text.all { it.isDigit() || it == '.' || it == ',' }) return null
        if (text.count { it == '.' || it == ',' } > 1) return null
        return text.replace(',', '.').toDoubleOrNull()
    }
}

/** Formatting helpers used for friendly display. */
object LengthFormat {
    /** 50.0 mm in CM -> "5 cm"; in INCH -> "1 15/16 in" (nearest 1/16). */
    fun format(mm: Double, unit: LengthUnit): String = when (unit) {
        LengthUnit.MM -> "${trim(mm, 1)} mm"
        LengthUnit.CM -> "${trim(mm / 10.0, 2)} cm"
        LengthUnit.INCH -> "${inchFraction(mm / 25.4)} in"
    }

    /** Nearest 1/16 inch as a mixed fraction: 2.125 -> "2 1/8". */
    fun inchFraction(inches: Double): String {
        val sixteenths = (inches * 16).roundToInt()
        val whole = sixteenths / 16
        var num = sixteenths % 16
        var den = 16
        while (num != 0 && num % 2 == 0) { num /= 2; den /= 2 }
        return when {
            num == 0 -> "$whole"
            whole == 0 -> "$num/$den"
            else -> "$whole $num/$den"
        }
    }

    fun trim(value: Double, decimals: Int): String {
        var factor = 1.0
        repeat(decimals) { factor *= 10 }
        val rounded = (value * factor).roundToInt() / factor
        val asLong = rounded.toLong()
        if (abs(rounded - asLong) < 1e-9) return asLong.toString()
        return rounded.toString()
    }

    /** "4%" / "0.5%" style percentage of a ratio deviation (0.04 -> "4%"). */
    fun percent(fraction: Double): String {
        val p = abs(fraction) * 100
        return if (p >= 1.95) "${p.roundToInt()}%" else "${trim(p, 1)}%"
    }
}

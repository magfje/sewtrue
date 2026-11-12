package app.truesize.calibration

import app.truesize.i18n.tr
import app.truesize.i18n.localNumber
import app.truesize.units.LengthFormat
import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * Correction factors applied when rendering, separately for the horizontal (X) and vertical (Y) axis.
 * A value of 1.04 means "draw everything 4% larger" (because the printer shrinks by ~3.85%).
 */
@Serializable
data class Correction(val scaleX: Double = 1.0, val scaleY: Double = 1.0) {
    val isIdentity: Boolean get() = abs(scaleX - 1.0) < 1e-9 && abs(scaleY - 1.0) < 1e-9

    companion object {
        val NONE = Correction()
    }
}

/** One measurement: what the test square/line should be, and what the person measured. Both in mm. */
data class AxisMeasurement(val expectedMm: Double, val measuredMm: Double) {
    /** How the printer scaled this axis while the given correction was active. */
    fun printerScale(activeCorrection: Double): Double = measuredMm / (expectedMm * activeCorrection)
}

sealed class CalibrationOutcome {
    /** Prints are already within tolerance: nothing changes. */
    data class AlreadyCorrect(val correction: Correction) : CalibrationOutcome()

    /** We computed a new correction. [printerScaleX]/[printerScaleY] describe what the printer was doing. */
    data class Corrected(
        val correction: Correction,
        val printerScaleX: Double,
        val printerScaleY: Double,
    ) : CalibrationOutcome()

    /**
     * Off by more than [CalibrationMath.SUSPICIOUS_DEVIATION]. Most likely wrong paper (A4 vs Letter),
     * a typo, or the wrong square was measured. We ask instead of silently correcting.
     */
    data class Suspicious(
        val printerScaleX: Double,
        val printerScaleY: Double,
        val proposed: Correction,
    ) : CalibrationOutcome()

    data class Invalid(val reason: String) : CalibrationOutcome()
}

object CalibrationMath {
    /** Differences smaller than this are below what a person can measure with a ruler (0.3% = 0.45 mm on 15 cm). */
    const val TOLERANCE = 0.003

    /** More than ~10% off is not a printer "fit to page" shrink: ask first. */
    const val SUSPICIOUS_DEVIATION = 0.10

    /** Corrections outside this band are refused outright (would be nonsense). */
    private const val MIN_SCALE = 0.5
    private const val MAX_SCALE = 2.0

    /**
     * @param x horizontal measurement
     * @param y vertical measurement, or null to assume the same scale as horizontal
     * @param active the correction that was applied when the measured test page was printed
     */
    fun evaluate(x: AxisMeasurement, y: AxisMeasurement?, active: Correction): CalibrationOutcome {
        if (x.expectedMm <= 0 || x.measuredMm <= 0) return CalibrationOutcome.Invalid(tr("Please enter both sizes."))
        if (y != null && (y.expectedMm <= 0 || y.measuredMm <= 0)) return CalibrationOutcome.Invalid(tr("Please enter both sizes."))

        val px = x.printerScale(active.scaleX)
        val py = y?.printerScale(active.scaleY) ?: px
        if (px !in MIN_SCALE..MAX_SCALE || py !in MIN_SCALE..MAX_SCALE) {
            return CalibrationOutcome.Invalid(tr("Those numbers are too far apart. Please measure again."))
        }
        val proposed = Correction(1.0 / px, 1.0 / py)
        // What the person actually saw on paper with the active correction.
        val rx = x.measuredMm / x.expectedMm
        val ry = y?.let { it.measuredMm / it.expectedMm } ?: rx
        if (abs(rx - 1) > SUSPICIOUS_DEVIATION || abs(ry - 1) > SUSPICIOUS_DEVIATION) {
            return CalibrationOutcome.Suspicious(px, py, proposed)
        }
        if (abs(rx - 1) < TOLERANCE && abs(ry - 1) < TOLERANCE) {
            return CalibrationOutcome.AlreadyCorrect(active)
        }
        return CalibrationOutcome.Corrected(proposed, px, py)
    }

    /** Correction to accept after the person confirmed a suspicious result. */
    fun accept(outcome: CalibrationOutcome.Suspicious): Correction = outcome.proposed

    /** Plain-language explanation for non-technical people. */
    fun describe(outcome: CalibrationOutcome): String = when (outcome) {
        is CalibrationOutcome.AlreadyCorrect -> tr("Spot on! Your prints come out at exactly the right size.")
        is CalibrationOutcome.Corrected -> describeScales(outcome.printerScaleX, outcome.printerScaleY) + " " + tr("We fixed that.")
        is CalibrationOutcome.Suspicious -> describeScales(outcome.printerScaleX, outcome.printerScaleY)
        is CalibrationOutcome.Invalid -> outcome.reason
    }

    fun describeScales(px: Double, py: Double): String {
        val sameish = abs(px - py) < TOLERANCE
        fun pct(scale: Double) = localNumber(LengthFormat.percent(scale - 1))
        return if (sameish) {
            val avg = (px + py) / 2
            when {
                abs(avg - 1) < TOLERANCE -> tr("Your printer was printing at the right size.")
                avg < 1 -> tr("Your printer was shrinking pages by {0}.", pct(avg))
                else -> tr("Your printer was enlarging pages by {0}.", pct(avg))
            }
        } else if (px < 1 && py < 1) {
            tr("Your printer was shrinking pages by {0} across and {1} top to bottom.", pct(px), pct(py))
        } else if (px > 1 && py > 1) {
            tr("Your printer was enlarging pages by {0} across and {1} top to bottom.", pct(px), pct(py))
        } else {
            fun signed(scale: Double) = (if (scale < 1) "−" else "+") + pct(scale)
            tr("Your printer was changing the size by {0} across and {1} top to bottom.", signed(px), signed(py))
        }
    }
}

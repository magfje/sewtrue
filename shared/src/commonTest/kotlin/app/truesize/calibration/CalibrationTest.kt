package app.truesize.calibration

import app.truesize.units.LengthFormat
import app.truesize.units.LengthUnit
import app.truesize.units.MeasurementParser
import app.truesize.units.ParsedLength
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalibrationTest {
    init { app.truesize.i18n.I18n.language = app.truesize.i18n.AppLanguage.ENGLISH }
    private fun near(a: Double, b: Double, eps: Double = 1e-6) = assertTrue(abs(a - b) < eps, "$a != $b")

    @Test
    fun shrinkingPrinterGetsInverseCorrection() {
        val out = CalibrationMath.evaluate(AxisMeasurement(50.0, 48.0), null, Correction.NONE)
        assertIs<CalibrationOutcome.Corrected>(out)
        near(out.printerScaleX, 0.96)
        near(out.correction.scaleX, 50.0 / 48.0)
        near(out.correction.scaleY, 50.0 / 48.0)
        assertEquals("Your printer was shrinking pages by 4%. We fixed that.", CalibrationMath.describe(out))
    }

    @Test
    fun separateAxes() {
        val out = CalibrationMath.evaluate(AxisMeasurement(150.0, 145.5), AxisMeasurement(150.0, 147.0), Correction.NONE)
        assertIs<CalibrationOutcome.Corrected>(out)
        near(out.correction.scaleX, 150.0 / 145.5)
        near(out.correction.scaleY, 150.0 / 147.0)
        assertTrue(CalibrationMath.describe(out).contains("across"))
    }

    @Test
    fun correctionComposesWithActiveCorrection() {
        // Printer shrinks 4%. First calibration overshoots: we measured 49 on 50 → correction 50/49.
        val first = CalibrationMath.evaluate(AxisMeasurement(50.0, 49.0), null, Correction.NONE) as CalibrationOutcome.Corrected
        // With that correction applied the printer (true scale 0.96) produces 50 * 50/49 * 0.96.
        val printed = 50.0 * first.correction.scaleX * 0.96
        val second = CalibrationMath.evaluate(AxisMeasurement(50.0, printed), null, first.correction) as CalibrationOutcome.Corrected
        near(second.correction.scaleX, 1 / 0.96)
        near(second.printerScaleX, 0.96)
    }

    @Test
    fun withinToleranceIsAlreadyCorrect() {
        val out = CalibrationMath.evaluate(AxisMeasurement(150.0, 150.3), null, Correction(1.04, 1.04))
        assertIs<CalibrationOutcome.AlreadyCorrect>(out)
        assertEquals(Correction(1.04, 1.04), out.correction)
    }

    @Test
    fun bigDifferenceAsksAboutPaper() {
        val out = CalibrationMath.evaluate(AxisMeasurement(50.0, 44.0), null, Correction.NONE)
        assertIs<CalibrationOutcome.Suspicious>(out)
        near(CalibrationMath.accept(out).scaleX, 50.0 / 44.0)
        assertIs<CalibrationOutcome.Invalid>(CalibrationMath.evaluate(AxisMeasurement(50.0, 5.0), null, Correction.NONE))
        assertIs<CalibrationOutcome.Invalid>(CalibrationMath.evaluate(AxisMeasurement(0.0, 5.0), null, Correction.NONE))
    }

    @Test
    fun enlargingIsDescribed() {
        val out = CalibrationMath.evaluate(AxisMeasurement(100.0, 101.5), null, Correction.NONE)
        assertEquals("Your printer was enlarging pages by 1.5%. We fixed that.", CalibrationMath.describe(out))
    }
}

class MeasurementParserTest {
    private fun p(s: String) = MeasurementParser.parse(s)

    @Test
    fun decimalsAndCommas() {
        assertEquals(ParsedLength(5.0, null), p("5"))
        assertEquals(ParsedLength(4.8, null), p("4,8"))
        assertEquals(ParsedLength(4.85, null), p(" 4.85 "))
        assertEquals(ParsedLength(15.0, LengthUnit.CM), p("15 cm"))
        assertEquals(ParsedLength(148.0, LengthUnit.MM), p("148mm"))
    }

    @Test
    fun fractions() {
        assertEquals(ParsedLength(2.125, null), p("2 1/8"))
        assertEquals(ParsedLength(2.125, null), p("2-1/8"))
        assertEquals(ParsedLength(0.0625, null), p("1/16"))
        assertEquals(ParsedLength(1.9375, LengthUnit.INCH), p("1 15/16 in"))
        assertEquals(ParsedLength(2.125, LengthUnit.INCH), p("2⅛\""))
        assertEquals(ParsedLength(0.5, null), p("½"))
        assertEquals(ParsedLength(5.875, LengthUnit.INCH), p("5 ⅞ inches"))
        assertEquals(ParsedLength(3.0 / 16, null), p("3⁄16"))
    }

    @Test
    fun rejectsNonsense() {
        assertNull(p(""))
        assertNull(p("abc"))
        assertNull(p("1/0"))
        assertNull(p("2.5 1/2"))
        assertNull(p("1 3/2"))
        assertNull(p("1.2.3"))
        assertNull(p("-3"))
    }

    @Test
    fun formatting() {
        assertEquals("2 1/8", LengthFormat.inchFraction(2.125))
        assertEquals("1 15/16", LengthFormat.inchFraction(1.94))
        assertEquals("3/16", LengthFormat.inchFraction(0.1875))
        assertEquals("5 cm", LengthFormat.format(50.0, LengthUnit.CM))
        assertEquals("2 in", LengthFormat.format(50.8, LengthUnit.INCH))
        assertEquals("4%", LengthFormat.percent(-0.04))
        assertEquals("0.5%", LengthFormat.percent(0.005))
    }
}

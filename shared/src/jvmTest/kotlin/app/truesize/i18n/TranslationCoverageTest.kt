package app.truesize.i18n

import app.truesize.calibration.AxisMeasurement
import app.truesize.calibration.CalibrationMath
import app.truesize.calibration.Correction
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Every tr("…") key in the app must have a Norwegian translation with the same placeholders. */
class TranslationCoverageTest {
    @AfterTest
    fun reset() { I18n.language = AppLanguage.SYSTEM }

    private fun sourceKeys(): Map<String, String> {
        val roots = listOf("src/commonMain/kotlin", "src/androidMain/kotlin").map { File(it) }
        check(roots.all { it.isDirectory }) { "Run from the shared module (working dir ${File(".").absolutePath})" }
        val keys = LinkedHashMap<String, String>()
        val re = Regex("""\btr\("((?:[^"\\]|\\.)*)"""")
        roots.forEach { root ->
            root.walkTopDown().filter { it.extension == "kt" && it.name != "Norwegian.kt" && it.name != "I18n.kt" }.forEach { f ->
                re.findAll(f.readText()).forEach { m -> keys[unescape(m.groupValues[1])] = f.name }
            }
        }
        return keys
    }

    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", "\n")

    private fun placeholders(s: String) = Regex("""\{\d+}""").findAll(s).map { it.value }.toSortedSet()

    @Test
    fun everyKeyIsTranslated() {
        val keys = sourceKeys()
        assertTrue(keys.size > 250, "found only ${keys.size} keys")
        val missing = keys.filterKeys { it !in Norwegian.strings }
        if (missing.isNotEmpty()) fail("Missing Norwegian translations:\n" + missing.entries.joinToString("\n") { "  ${it.value}: \"${it.key}\"" })
        val templated = keys.keys.filter { '$' in it }
        assertTrue(templated.isEmpty(), "Keys must use {0} placeholders, not string templates: $templated")
    }

    @Test
    fun placeholdersMatch() {
        val bad = Norwegian.strings.filter { (k, v) -> placeholders(k) != placeholders(v) }
        assertTrue(bad.isEmpty(), "Placeholder mismatch: $bad")
    }

    @Test
    fun noUnusedTranslations() {
        val keys = sourceKeys().keys
        val unused = Norwegian.strings.keys - keys
        assertTrue(unused.isEmpty(), "Translations no longer used in code: $unused")
    }

    @Test
    fun printedTextOnlyUsesBlockFontGlyphs() {
        // Upper-case keys are printed on paper with the block font: every character needs a glyph.
        val printed = Norwegian.strings.filter { (k, _) -> k.any { it.isLetter() } && k.filter { it.isLetter() }.all { it.isUpperCase() } && k.length > 3 }
        val fallback = app.truesize.render.BlockFont.glyph('\u0001')
        printed.values.flatMap { it.toList() }.toSet().filter { !it.isWhitespace() && it != '{' && it != '}' && !it.isDigit() }.forEach { c ->
            assertTrue(app.truesize.render.BlockFont.glyph(c) != fallback, "No block-font glyph for '$c'")
        }
    }

    @Test
    fun norwegianOutput() {
        I18n.language = AppLanguage.NORWEGIAN
        assertEquals("Side 3 av 7", tr("Page {0} of {1}", 3, 7))
        val out = CalibrationMath.evaluate(AxisMeasurement(50.0, 48.0), null, Correction.NONE)
        assertEquals("Skriveren din krympet sidene med 4\u00A0%. Det har vi rettet opp.", CalibrationMath.describe(out))
        val small = CalibrationMath.evaluate(AxisMeasurement(100.0, 101.5), null, Correction.NONE)
        assertEquals("Skriveren din forstørret sidene med 1,5\u00A0%. Det har vi rettet opp.", CalibrationMath.describe(small))
        assertEquals("4,85", localNumber("4.85"))
        I18n.language = AppLanguage.ENGLISH
        assertEquals("Page 3 of 7", tr("Page {0} of {1}", 3, 7))
        assertEquals("4.85", localNumber("4.85"))
    }
}

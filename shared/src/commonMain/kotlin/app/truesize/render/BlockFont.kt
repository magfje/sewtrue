package app.truesize.render

/**
 * A tiny 5×7 block font, so marks and labels look identical in every print path and on every platform.
 * Each glyph is 7 rows of 5 characters ('#' = ink).
 */
object BlockFont {
    const val WIDTH = 5
    const val HEIGHT = 7
    /** Advance per character, in glyph cells (5 + 1 spacing). */
    const val ADVANCE = 6

    private val glyphs: Map<Char, List<String>> = mapOf(
        'A' to listOf(" ### ", "#   #", "#   #", "#####", "#   #", "#   #", "#   #"),
        'B' to listOf("#### ", "#   #", "#   #", "#### ", "#   #", "#   #", "#### "),
        'C' to listOf(" ### ", "#   #", "#    ", "#    ", "#    ", "#   #", " ### "),
        'D' to listOf("#### ", "#   #", "#   #", "#   #", "#   #", "#   #", "#### "),
        'E' to listOf("#####", "#    ", "#    ", "#### ", "#    ", "#    ", "#####"),
        'F' to listOf("#####", "#    ", "#    ", "#### ", "#    ", "#    ", "#    "),
        'G' to listOf(" ### ", "#   #", "#    ", "# ###", "#   #", "#   #", " ####"),
        'H' to listOf("#   #", "#   #", "#   #", "#####", "#   #", "#   #", "#   #"),
        'I' to listOf(" ### ", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ", " ### "),
        'J' to listOf("  ###", "   # ", "   # ", "   # ", "   # ", "#  # ", " ##  "),
        'K' to listOf("#   #", "#  # ", "# #  ", "##   ", "# #  ", "#  # ", "#   #"),
        'L' to listOf("#    ", "#    ", "#    ", "#    ", "#    ", "#    ", "#####"),
        'M' to listOf("#   #", "## ##", "# # #", "# # #", "#   #", "#   #", "#   #"),
        'N' to listOf("#   #", "##  #", "# # #", "#  ##", "#   #", "#   #", "#   #"),
        'O' to listOf(" ### ", "#   #", "#   #", "#   #", "#   #", "#   #", " ### "),
        'P' to listOf("#### ", "#   #", "#   #", "#### ", "#    ", "#    ", "#    "),
        'Q' to listOf(" ### ", "#   #", "#   #", "#   #", "# # #", "#  # ", " ## #"),
        'R' to listOf("#### ", "#   #", "#   #", "#### ", "# #  ", "#  # ", "#   #"),
        'S' to listOf(" ####", "#    ", "#    ", " ### ", "    #", "    #", "#### "),
        'T' to listOf("#####", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ", "  #  "),
        'U' to listOf("#   #", "#   #", "#   #", "#   #", "#   #", "#   #", " ### "),
        'V' to listOf("#   #", "#   #", "#   #", "#   #", "#   #", " # # ", "  #  "),
        'W' to listOf("#   #", "#   #", "#   #", "# # #", "# # #", "# # #", " # # "),
        'X' to listOf("#   #", "#   #", " # # ", "  #  ", " # # ", "#   #", "#   #"),
        'Y' to listOf("#   #", "#   #", " # # ", "  #  ", "  #  ", "  #  ", "  #  "),
        'Z' to listOf("#####", "    #", "   # ", "  #  ", " #   ", "#    ", "#####"),
        '0' to listOf(" ### ", "#   #", "#  ##", "# # #", "##  #", "#   #", " ### "),
        '1' to listOf("  #  ", " ##  ", "  #  ", "  #  ", "  #  ", "  #  ", " ### "),
        '2' to listOf(" ### ", "#   #", "    #", "   # ", "  #  ", " #   ", "#####"),
        '3' to listOf("#####", "   # ", "  #  ", "   # ", "    #", "#   #", " ### "),
        '4' to listOf("   # ", "  ## ", " # # ", "#  # ", "#####", "   # ", "   # "),
        '5' to listOf("#####", "#    ", "#### ", "    #", "    #", "#   #", " ### "),
        '6' to listOf("  ## ", " #   ", "#    ", "#### ", "#   #", "#   #", " ### "),
        '7' to listOf("#####", "    #", "   # ", "  #  ", " #   ", " #   ", " #   "),
        '8' to listOf(" ### ", "#   #", "#   #", " ### ", "#   #", "#   #", " ### "),
        '9' to listOf(" ### ", "#   #", "#   #", " ####", "    #", "   # ", " ##  "),
        ' ' to listOf("     ", "     ", "     ", "     ", "     ", "     ", "     "),
        '.' to listOf("     ", "     ", "     ", "     ", "     ", " ##  ", " ##  "),
        ',' to listOf("     ", "     ", "     ", "     ", " ##  ", "  #  ", " #   "),
        ':' to listOf("     ", " ##  ", " ##  ", "     ", " ##  ", " ##  ", "     "),
        '-' to listOf("     ", "     ", "     ", "#####", "     ", "     ", "     "),
        '+' to listOf("     ", "  #  ", "  #  ", "#####", "  #  ", "  #  ", "     "),
        '/' to listOf("    #", "    #", "   # ", "  #  ", " #   ", "#    ", "#    "),
        '(' to listOf("   # ", "  #  ", " #   ", " #   ", " #   ", "  #  ", "   # "),
        ')' to listOf(" #   ", "  #  ", "   # ", "   # ", "   # ", "  #  ", " #   "),
        '%' to listOf("##   ", "##  #", "   # ", "  #  ", " #   ", "#  ##", "   ##"),
        '!' to listOf("  #  ", "  #  ", "  #  ", "  #  ", "  #  ", "     ", "  #  "),
        '?' to listOf(" ### ", "#   #", "    #", "   # ", "  #  ", "     ", "  #  "),
        '\'' to listOf("  #  ", "  #  ", "     ", "     ", "     ", "     ", "     "),
        '"' to listOf(" # # ", " # # ", "     ", "     ", "     ", "     ", "     "),
        '=' to listOf("     ", "     ", "#####", "     ", "#####", "     ", "     "),
        '>' to listOf(" #   ", "  #  ", "   # ", "    #", "   # ", "  #  ", " #   "),
        '<' to listOf("   # ", "  #  ", " #   ", "#    ", " #   ", "  #  ", "   # "),
        'Æ' to listOf(" ####", "# #  ", "# #  ", "#### ", "# #  ", "# #  ", "# ###"),
        'Ø' to listOf(" ### ", "#  ##", "# # #", "# # #", "# # #", "##  #", " ### "),
        'Å' to listOf("  #  ", " # # ", "  #  ", " # # ", "#   #", "#####", "#   #"),
        'x' to listOf("     ", "     ", "#   #", " # # ", "  #  ", " # # ", "#   #"),
    )

    private val fallback = listOf("#####", "#   #", "#   #", "#   #", "#   #", "#   #", "#####")

    fun glyph(c: Char): List<String> = glyphs[c] ?: glyphs[c.uppercaseChar()] ?: when (c) {
        '×' -> glyphs.getValue('x')
        '½' -> glyphs.getValue('/')
        else -> fallback
    }

    /** Width in mm of [text] at capital height [heightMm]. */
    fun widthMm(text: String, heightMm: Double): Double {
        if (text.isEmpty()) return 0.0
        val cell = heightMm / HEIGHT
        return (text.length * ADVANCE - 1) * cell
    }
}

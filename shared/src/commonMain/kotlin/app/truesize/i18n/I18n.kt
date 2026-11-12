package app.truesize.i18n

/** Languages the app speaks. SYSTEM follows the phone. */
enum class AppLanguage(val code: String?) { SYSTEM(null), ENGLISH("en"), NORWEGIAN("nb") }

/** Phone language, e.g. "nb", "no", "nn", "en". */
expect fun systemLanguageCode(): String

/**
 * Tiny translation layer that works everywhere in shared code (UI, controller, printed marks).
 * The English text is the key; translations live in a map per language and fall back to English.
 * Placeholders are {0}, {1}… so keys stay constant. A unit test checks that every tr() key has a translation.
 */
object I18n {
    var language: AppLanguage = AppLanguage.SYSTEM

    val isNorwegian: Boolean
        get() = when (language) {
            AppLanguage.NORWEGIAN -> true
            AppLanguage.ENGLISH -> false
            AppLanguage.SYSTEM -> systemLanguageCode().lowercase().let { it == "nb" || it == "no" || it == "nn" }
        }

    fun translate(key: String): String = if (isNorwegian) Norwegian.strings[key] ?: key else key
}

/** Translates [key] and fills in {0}, {1}… with [args]. */
fun tr(key: String, vararg args: Any?): String {
    var s = I18n.translate(key)
    args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
    return s
}

/** Norwegian number style: decimal comma and a non-breaking space before % ("1.5%" → "1,5 %"). */
fun localNumber(text: String): String =
    if (I18n.isNorwegian) text.replace('.', ',').replace(Regex("""(\d)%"""), "$1\u00A0%") else text

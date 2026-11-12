package app.truesize.i18n

actual fun systemLanguageCode(): String = java.util.Locale.getDefault().language

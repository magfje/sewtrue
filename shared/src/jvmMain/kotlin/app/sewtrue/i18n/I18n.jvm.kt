package app.sewtrue.i18n

actual fun systemLanguageCode(): String = java.util.Locale.getDefault().language

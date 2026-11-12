package app.truesize.platform

import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

actual object Zlib {
    actual fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = ByteArrayOutputStream(maxOf(64, data.size * 3))
        val buf = ByteArray(16384)
        try {
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                out.write(buf, 0, n)
            }
        } catch (_: DataFormatException) {
            // Damaged stream: keep what we have.
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    actual fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream(data.size / 2 + 64)
        val buf = ByteArray(16384)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return out.toByteArray()
    }
}

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun formatDate(epochMillis: Long): String {
    val locale = when (app.truesize.i18n.I18n.language) {
        app.truesize.i18n.AppLanguage.NORWEGIAN -> java.util.Locale.forLanguageTag("nb-NO")
        app.truesize.i18n.AppLanguage.ENGLISH -> java.util.Locale.ENGLISH
        app.truesize.i18n.AppLanguage.SYSTEM -> java.util.Locale.getDefault()
    }
    return DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(epochMillis))
}

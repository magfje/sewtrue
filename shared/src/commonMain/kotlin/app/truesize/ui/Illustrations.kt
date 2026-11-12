package app.truesize.ui

import app.truesize.i18n.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Friendly vector illustrations drawn in code (no bitmaps), coloured from the theme so they work in dark mode.
 * Each is a 1:1 canvas; coordinates are fractions of the size.
 */
private class Palette(val primary: Color, val primaryLight: Color, val secondary: Color, val secondaryLight: Color, val accent: Color, val paper: Color, val ink: Color)

@Composable
private fun palette() = MaterialTheme.colorScheme.let {
    Palette(it.primary, it.primaryContainer, it.secondary, it.secondaryContainer, it.tertiary, it.surface, it.onSurface)
}

@Composable
private fun Illustration(description: String, size: Dp, modifier: Modifier, draw: DrawScope.(Palette) -> Unit) {
    val p = palette()
    Canvas(modifier.size(size).semantics { contentDescription = description }) { draw(p) }
}

private fun DrawScope.blob(color: Color) {
    val w = size.width
    val path = Path().apply {
        moveTo(w * 0.5f, w * 0.06f)
        cubicTo(w * 0.82f, w * 0.04f, w * 0.97f, w * 0.3f, w * 0.94f, w * 0.55f)
        cubicTo(w * 0.91f, w * 0.83f, w * 0.68f, w * 0.97f, w * 0.45f, w * 0.94f)
        cubicTo(w * 0.17f, w * 0.91f, w * 0.03f, w * 0.7f, w * 0.06f, w * 0.45f)
        cubicTo(w * 0.09f, w * 0.2f, w * 0.25f, w * 0.07f, w * 0.5f, w * 0.06f)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.sheet(x: Float, y: Float, w: Float, h: Float, p: Palette, angle: Float = 0f) {
    rotate(angle, Offset(x + w / 2, y + h / 2)) {
        drawRoundRect(Color.Black.copy(alpha = 0.08f), Offset(x + 4, y + 6), Size(w, h), CornerRadius(10f))
        drawRoundRect(p.paper, Offset(x, y), Size(w, h), CornerRadius(10f))
        drawRoundRect(p.ink.copy(alpha = 0.15f), Offset(x, y), Size(w, h), CornerRadius(10f), style = Stroke(2f))
    }
}

/** A pattern sheet with a dashed pattern piece and a pair of scissors. */
@Composable
fun PatternIllustration(modifier: Modifier = Modifier, size: Dp = 200.dp) = Illustration(tr("Sewing pattern"), size, modifier) { p ->
    val w = this.size.width
    blob(p.primaryLight)
    sheet(w * 0.24f, w * 0.16f, w * 0.52f, w * 0.68f, p, -6f)
    rotate(-6f, Offset(w * 0.5f, w * 0.5f)) {
        val piece = Path().apply {
            moveTo(w * 0.36f, w * 0.28f)
            lineTo(w * 0.58f, w * 0.26f)
            quadraticTo(w * 0.66f, w * 0.45f, w * 0.62f, w * 0.7f)
            lineTo(w * 0.38f, w * 0.72f)
            quadraticTo(w * 0.32f, w * 0.5f, w * 0.36f, w * 0.28f)
            close()
        }
        drawPath(piece, p.primary.copy(alpha = 0.12f))
        drawPath(piece, p.primary, style = Stroke(w * 0.012f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(w * 0.03f, w * 0.02f))))
        // grain line arrow
        drawLine(p.secondary, Offset(w * 0.49f, w * 0.36f), Offset(w * 0.49f, w * 0.62f), w * 0.01f, StrokeCap.Round)
        drawLine(p.secondary, Offset(w * 0.49f, w * 0.36f), Offset(w * 0.46f, w * 0.4f), w * 0.01f, StrokeCap.Round)
        drawLine(p.secondary, Offset(w * 0.49f, w * 0.36f), Offset(w * 0.52f, w * 0.4f), w * 0.01f, StrokeCap.Round)
        // test square
        drawRect(p.ink.copy(alpha = 0.7f), Offset(w * 0.6f, w * 0.72f), Size(w * 0.08f, w * 0.08f), style = Stroke(w * 0.008f))
    }
    // scissors
    val sx = w * 0.72f
    val sy = w * 0.22f
    drawCircle(p.secondary, w * 0.045f, Offset(sx, sy), style = Stroke(w * 0.016f))
    drawCircle(p.secondary, w * 0.045f, Offset(sx + w * 0.1f, sy + w * 0.03f), style = Stroke(w * 0.016f))
    drawLine(p.ink.copy(alpha = 0.7f), Offset(sx + w * 0.03f, sy + w * 0.04f), Offset(sx - w * 0.04f, sy + w * 0.2f), w * 0.016f, StrokeCap.Round)
    drawLine(p.ink.copy(alpha = 0.7f), Offset(sx + w * 0.08f, sy + w * 0.06f), Offset(sx - w * 0.07f, sy + w * 0.17f), w * 0.016f, StrokeCap.Round)
}

/** A friendly printer with a page coming out. */
@Composable
fun PrinterIllustration(modifier: Modifier = Modifier, size: Dp = 180.dp) = Illustration(tr("Printer"), size, modifier) { p ->
    val w = this.size.width
    blob(p.secondaryLight)
    // paper in
    sheet(w * 0.33f, w * 0.18f, w * 0.34f, w * 0.24f, p)
    // body
    drawRoundRect(p.secondary, Offset(w * 0.2f, w * 0.36f), Size(w * 0.6f, w * 0.26f), CornerRadius(w * 0.06f))
    drawRoundRect(p.ink.copy(alpha = 0.25f), Offset(w * 0.28f, w * 0.5f), Size(w * 0.44f, w * 0.04f), CornerRadius(w * 0.02f))
    drawCircle(p.accent, w * 0.022f, Offset(w * 0.7f, w * 0.43f))
    // page out with a square
    sheet(w * 0.32f, w * 0.56f, w * 0.36f, w * 0.26f, p)
    drawRect(p.primary, Offset(w * 0.45f, w * 0.63f), Size(w * 0.1f, w * 0.1f), style = Stroke(w * 0.012f))
}

/** A ruler measuring a square. */
@Composable
fun MeasureIllustration(modifier: Modifier = Modifier, size: Dp = 180.dp) = Illustration(tr("Ruler measuring the test square"), size, modifier) { p ->
    val w = this.size.width
    blob(p.primaryLight)
    sheet(w * 0.18f, w * 0.14f, w * 0.64f, w * 0.72f, p)
    drawRect(p.ink.copy(alpha = 0.85f), Offset(w * 0.33f, w * 0.3f), Size(w * 0.3f, w * 0.3f), style = Stroke(w * 0.012f))
    // ruler
    rotate(-8f, Offset(w * 0.5f, w * 0.68f)) {
        drawRoundRect(p.accent, Offset(w * 0.12f, w * 0.62f), Size(w * 0.76f, w * 0.12f), CornerRadius(w * 0.02f))
        for (i in 0..18) {
            val x = w * 0.15f + i * w * 0.0389f
            val long = i % 5 == 0
            drawLine(p.ink.copy(alpha = 0.7f), Offset(x, w * 0.62f), Offset(x, w * (if (long) 0.68f else 0.65f)), w * 0.006f)
        }
    }
}

/** A big check with a few confetti dots. */
@Composable
fun SuccessIllustration(modifier: Modifier = Modifier, size: Dp = 160.dp) = Illustration(tr("Success"), size, modifier) { p ->
    val w = this.size.width
    blob(p.secondaryLight)
    drawCircle(p.secondary, w * 0.24f, Offset(w * 0.5f, w * 0.5f))
    val check = Path().apply {
        moveTo(w * 0.39f, w * 0.5f)
        lineTo(w * 0.47f, w * 0.58f)
        lineTo(w * 0.62f, w * 0.42f)
    }
    drawPath(check, Color.White, style = Stroke(w * 0.045f, cap = StrokeCap.Round))
    listOf(
        Triple(0.2f, 0.25f, p.primary), Triple(0.82f, 0.3f, p.accent), Triple(0.78f, 0.8f, p.primary),
        Triple(0.18f, 0.72f, p.accent), Triple(0.5f, 0.13f, p.secondary),
    ).forEach { (x, y, c) -> drawCircle(c, w * 0.025f, Offset(w * x, w * y)) }
}

/** Two sheets taped together: tiling. */
@Composable
fun TilesIllustration(modifier: Modifier = Modifier, size: Dp = 120.dp) = Illustration(tr("Pages taped together"), size, modifier) { p ->
    val w = this.size.width
    blob(p.primaryLight)
    sheet(w * 0.14f, w * 0.2f, w * 0.38f, w * 0.52f, p)
    sheet(w * 0.46f, w * 0.26f, w * 0.38f, w * 0.52f, p)
    drawRect(p.accent.copy(alpha = 0.55f), Offset(w * 0.43f, w * 0.4f), Size(w * 0.12f, w * 0.06f))
    drawRect(p.accent.copy(alpha = 0.55f), Offset(w * 0.43f, w * 0.6f), Size(w * 0.12f, w * 0.06f))
    drawLine(p.primary, Offset(w * 0.24f, w * 0.36f), Offset(w * 0.74f, w * 0.62f), w * 0.012f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(w * 0.03f, w * 0.02f)))
}

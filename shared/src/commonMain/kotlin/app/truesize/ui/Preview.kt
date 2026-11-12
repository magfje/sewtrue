package app.truesize.ui

import app.truesize.i18n.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.truesize.app.AppController
import app.truesize.paper.Margins
import app.truesize.render.SheetPlan

/**
 * Shows a sheet as it will print, with the edges the printer can't reach striped.
 * Content that falls in the stripes will be missing on paper.
 */
@Composable
fun SheetPreview(
    controller: AppController,
    sheet: SheetPlan,
    margins: Margins,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 320.dp,
    description: String = tr("Preview of the printed page"),
) {
    val image by produceState<ImageBitmap?>(null, sheet) {
        value = controller.renderPreview(sheet, 520)?.let { (px, w, h) -> pixelsToImageBitmap(px, w, h) }
    }
    val ratio = (sheet.sheet.width / sheet.sheet.height).toFloat()
    val stripe = MaterialTheme.colorScheme.tertiary
    Box(
        modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .aspectRatio(ratio)
            .shadow(6.dp, MaterialTheme.shapes.extraSmall)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.extraSmall)
            .clipToBounds()
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        val img = image
        if (img == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(32.dp)) }
        } else {
            Image(img, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
        if (!margins.isBorderless) {
            Canvas(Modifier.fillMaxSize()) {
                val sx = size.width / sheet.sheet.width.toFloat()
                val sy = size.height / sheet.sheet.height.toFloat()
                val l = margins.left.toFloat() * sx
                val r = size.width - margins.right.toFloat() * sx
                val t = margins.top.toFloat() * sy
                val b = size.height - margins.bottom.toFloat() * sy
                val color = stripe.copy(alpha = 0.45f)
                fun hatch(x0: Float, y0: Float, x1: Float, y1: Float) {
                    clipRect(x0, y0, x1, y1) {
                        drawRect(stripe.copy(alpha = 0.12f), Offset(x0, y0), Size(x1 - x0, y1 - y0))
                        var d = -size.height
                        while (d < size.width) {
                            drawLine(color, Offset(d, size.height), Offset(d + size.height, 0f), 1.5f)
                            d += 7f
                        }
                    }
                }
                hatch(0f, 0f, size.width, t)
                hatch(0f, b, size.width, size.height)
                hatch(0f, t, l, b)
                hatch(r, t, size.width, b)
            }
        }
    }
}

/** Plain page thumbnail used in the page picker. */
@Composable
fun PageThumbnail(controller: AppController, index: Int, modifier: Modifier = Modifier, ratio: Float) {
    val image by produceState<ImageBitmap?>(null, index) {
        value = controller.renderPagePreview(index, 200)?.let { (px, w, h) -> pixelsToImageBitmap(px, w, h) }
    }
    Box(modifier.aspectRatio(ratio).border(1.dp, MaterialTheme.colorScheme.outlineVariant).semantics { contentDescription = tr("Page {0}", index + 1) }) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

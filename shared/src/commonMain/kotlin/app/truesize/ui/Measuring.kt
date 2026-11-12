package app.truesize.ui

import app.truesize.i18n.localNumber
import app.truesize.i18n.tr
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.truesize.app.AppController
import app.truesize.app.UiState
import app.truesize.units.LengthFormat
import app.truesize.units.LengthUnit
import app.truesize.units.MeasurementParser
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- units helpers

/** Dial steps: snap resolution, small and big button steps (all mm). */
private data class DialSteps(val snapMm: Double, val smallMm: Double, val bigMm: Double, val smallLabel: String, val bigLabel: String)

private fun stepsFor(unit: LengthUnit) = if (unit == LengthUnit.INCH) {
    DialSteps(25.4 / 16, 25.4 / 16, 25.4 / 4, "1/16", "1/4")
} else {
    DialSteps(0.5, 1.0, 5.0, "1mm", "5mm")
}

private fun snap(mm: Double, unit: LengthUnit): Double {
    val s = stepsFor(unit).snapMm
    return (mm / s).roundToInt() * s
}

/** "4.85 cm" or "1 15/16 in". */
fun formatMeasure(mm: Double, unit: LengthUnit): String = when (unit) {
    LengthUnit.INCH -> "${LengthFormat.inchFraction(mm / 25.4)} in"
    LengthUnit.MM -> "${localNumber(LengthFormat.trim(mm, 1))} mm"
    LengthUnit.CM -> "${localNumber(LengthFormat.trim(mm / 10, 2))} cm"
}

/** Spoken form for screen readers: "1 and 15/16 inches". */
private fun spokenMeasure(mm: Double, unit: LengthUnit): String = when (unit) {
    LengthUnit.INCH -> tr("{0} inches", LengthFormat.inchFraction(mm / 25.4).replace(" ", tr(" and ")))
    else -> tr("{0} centimetres", localNumber(LengthFormat.trim(mm / 10, 2)))
}

// ---------------------------------------------------------------- measure (question) page

@Composable
fun MeasureScreen(c: AppController, s: UiState) {
    val t = s.lastTest
    val onSheet = t?.calibrationSheet == true
    StepScaffold(
        title = if (onSheet) tr("Do the lines measure right?") else tr("Does the square measure right?"),
        onBack = { c.back() },
        flowStep = FlowStep.MEASURE,
        bottom = {
            Button(
                onClick = c::itsCorrect,
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
            ) { Text(tr("It's correct ✓"), style = MaterialTheme.typography.titleLarge) }
            SecondaryButton(tr("No, it's a bit off"), c::openAdjust, icon = Icons.Rounded.Straighten)
        },
    ) {
        CenteredIllustration { MeasureIllustration(size = 190.dp) }
        Body(
            if (onSheet) tr("Lay a ruler along the long line across the page. It should be exactly {0}.", formatMeasure(s.measure.expectedMm ?: 150.0, s.measure.unit))
            else tr("Measure the test square on the printed page with a ruler, from outside edge to outside edge."),
        )
        Text(tr("Measure carefully along the edge of the ruler. Half a millimetre (or a 1/16 inch) is close enough."), style = CaptionStyle)
    }
}

// ---------------------------------------------------------------- adjust page

@Composable
fun AdjustScreen(c: AppController, s: UiState) {
    val m = s.measure
    var typing by remember { mutableStateOf<TypeTarget?>(null) }
    val onSheet = s.lastTest?.calibrationSheet == true
    StepScaffold(
        title = tr("What did you measure?"),
        onBack = { c.back() },
        flowStep = FlowStep.MEASURE,
        bottom = {
            m.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
            BigButton(tr("Fix the size"), c::submitMeasurement, enabled = m.expectedMm != null)
        },
    ) {
        // Unit switch: a person may own an inch ruler even with metric settings.
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(LengthUnit.CM to tr("cm / mm"), LengthUnit.INCH to tr("inches")).forEachIndexed { i, (u, label) ->
                SegmentedButton(
                    selected = m.unit == u, onClick = { c.setMeasureUnit(u) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(label, style = MaterialTheme.typography.titleMedium) }
            }
        }

        // 1. What it should be.
        Text(if (onSheet) tr("The line should be") else tr("The square should be"), style = MaterialTheme.typography.titleMedium)
        if (m.expectedFixed && m.expectedMm != null) {
            Text(formatMeasure(m.expectedMm, m.unit), style = MaterialTheme.typography.headlineMedium)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ValueButton(
                    text = m.expectedMm?.let { formatMeasure(it, m.unit) } ?: tr("Tap to choose"),
                    description = m.expectedMm?.let { tr("Expected size: {0}. Tap to type.", spokenMeasure(it, m.unit)) } ?: tr("Expected size not chosen. Tap to type."),
                    onClick = { typing = TypeTarget.EXPECTED },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val quick = if (m.unit == LengthUnit.INCH) listOf(1.0, 2.0, 3.0, 4.0).map { it * 25.4 } else listOf(30.0, 50.0, 100.0)
                quick.forEach { mm ->
                    AssistChip(onClick = { c.setExpected(mm) }, label = { Text(formatMeasure(mm, m.unit)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }

        HorizontalDivider()

        // 2. What it measures.
        if (m.expectedMm == null) {
            Text(tr("Choose what the square should measure first. It's printed next to the square on the pattern."), style = CaptionStyle)
        } else {
            Text(if (onSheet) tr("Across, the line measures") else tr("Across, the square measures"), style = MaterialTheme.typography.titleMedium)
            RulerDial(
                valueMm = m.widthMm ?: m.expectedMm,
                expectedMm = m.expectedMm,
                unit = m.unit,
                label = tr("across"),
                onChange = { v -> c.updateMeasure { it.copy(widthMm = v) } },
                onTapValue = { typing = TypeTarget.WIDTH },
            )
            DifferenceNote(m.widthMm ?: m.expectedMm, m.expectedMm)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .toggleable(!m.heightSameAsWidth, role = Role.Switch) { on -> c.updateMeasure { it.copy(heightSameAsWidth = !on) } },
            ) {
                Text(tr("Top to bottom is different"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(!m.heightSameAsWidth, onCheckedChange = null)
            }
            if (!m.heightSameAsWidth) {
                Text(if (onSheet) tr("Down, the line measures") else tr("Top to bottom, it measures"), style = MaterialTheme.typography.titleMedium)
                RulerDial(
                    valueMm = m.heightMm ?: m.expectedMm,
                    expectedMm = m.expectedMm,
                    unit = m.unit,
                    label = tr("top to bottom"),
                    onChange = { v -> c.updateMeasure { it.copy(heightMm = v) } },
                    onTapValue = { typing = TypeTarget.HEIGHT },
                )
                DifferenceNote(m.heightMm ?: m.expectedMm, m.expectedMm)
            }
        }
    }

    typing?.let { target ->
        val current = when (target) {
            TypeTarget.EXPECTED -> m.expectedMm
            TypeTarget.WIDTH -> m.widthMm
            TypeTarget.HEIGHT -> m.heightMm
        }
        TypeValueDialog(
            title = when (target) {
                TypeTarget.EXPECTED -> tr("The square should be")
                TypeTarget.WIDTH -> tr("Across, it measures")
                TypeTarget.HEIGHT -> tr("Top to bottom, it measures")
            },
            unit = m.unit,
            initialMm = current,
            onDismiss = { typing = null },
            onDone = { mm ->
                when (target) {
                    TypeTarget.EXPECTED -> c.setExpected(mm)
                    TypeTarget.WIDTH -> c.updateMeasure { it.copy(widthMm = mm) }
                    TypeTarget.HEIGHT -> c.updateMeasure { it.copy(heightMm = mm) }
                }
                typing = null
            },
        )
    }
}

private enum class TypeTarget { EXPECTED, WIDTH, HEIGHT }

@Composable
private fun ValueButton(text: String, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.heightIn(min = 56.dp).semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.headlineSmall, maxLines = 1, softWrap = false)
            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.padding(start = 10.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DifferenceNote(valueMm: Double, expectedMm: Double) {
    val ratio = valueMm / expectedMm - 1
    val text = when {
        abs(ratio) < 0.003 -> tr("That's the right size.")
        ratio < 0 -> tr("That's {0} smaller than it should be.", localNumber(LengthFormat.percent(ratio)))
        else -> tr("That's {0} bigger than it should be.", localNumber(LengthFormat.percent(ratio)))
    }
    Text(text, style = CaptionStyle, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

/**
 * A tape-measure style dial: drag (or fling) the ruler under the centre marker, nudge with the buttons, or tap the
 * number to type it. Snaps to ½ mm or 1/16 inch, with a light tick of haptic feedback per step.
 */
@Composable
fun RulerDial(
    valueMm: Double,
    expectedMm: Double,
    unit: LengthUnit,
    label: String,
    onChange: (Double) -> Unit,
    onTapValue: () -> Unit,
) {
    val steps = stepsFor(unit)
    val minMm = maxOf(1.0, expectedMm * 0.5)
    val maxMm = expectedMm * 1.5
    fun clamp(v: Double) = v.coerceIn(minMm, maxMm)
    val currentValue by rememberUpdatedState(valueMm)
    val currentOnChange by rememberUpdatedState(onChange)
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // On-screen spacing: 10 dp per mm, or 7 dp per 1/16 inch (so the ruler feels like a real one, magnified).
    val pxPerMm = with(density) { (if (unit == LengthUnit.INCH) 7.dp.toPx() * 16 / 25.4f else 10.dp.toPx()) }
    var raw by remember { mutableStateOf(valueMm) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(valueMm) { if (!dragging) raw = valueMm }

    fun emit(v: Double) {
        val snapped = clamp(snap(v, unit))
        if (snapped != currentValue) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            currentOnChange(snapped)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        // The value: tap to type.
        ValueButton(formatMeasure(valueMm, unit), tr("Measured {0}: {1}. Tap to type.", label, spokenMeasure(valueMm, unit)), onTapValue)

        // The ruler.
        val tickColor = MaterialTheme.colorScheme.onTertiaryContainer
        val rulerColor = MaterialTheme.colorScheme.tertiaryContainer
        val markerColor = MaterialTheme.colorScheme.primary
        val expectedColor = MaterialTheme.colorScheme.secondary
        val measurer = rememberTextMeasurer()
        val labelStyle = TextStyle(fontSize = 13.sp, color = tickColor)
        Canvas(
            Modifier.fillMaxWidth().height(92.dp)
                .semantics {
                    contentDescription = tr("Ruler. Drag left or right to set what you measured {0}.", label)
                    stateDescription = spokenMeasure(valueMm, unit)
                    customActions = listOf(
                        CustomAccessibilityAction(tr("Increase")) { emit(currentValue + steps.smallMm); true },
                        CustomAccessibilityAction(tr("Decrease")) { emit(currentValue - steps.smallMm); true },
                    )
                }
                .pointerInput(unit, expectedMm) {
                    val tracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = true; raw = currentValue; tracker.resetTracking() },
                        onDragEnd = {
                            val v = tracker.calculateVelocity().x
                            scope.launch {
                                // Fling: keep the tape moving and slow it down, then settle on a step.
                                var last = 0f
                                AnimationState(0f, -v).animateDecay(exponentialDecay(frictionMultiplier = 8f)) {
                                    raw = clamp(raw + (value - last) / pxPerMm)
                                    last = value
                                    emit(raw)
                                }
                                dragging = false
                                emit(raw)
                            }
                        },
                        onDragCancel = { dragging = false },
                    ) { change, dx ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        // Moving the tape left shows bigger numbers under the marker.
                        raw = clamp(raw - dx / pxPerMm)
                        emit(raw)
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val cx = w / 2
            drawRoundRect(rulerColor, Offset(0f, 8f), Size(w, h - 16f), CornerRadius(18f))
            val shown = if (dragging) raw else valueMm
            val minor = if (unit == LengthUnit.INCH) 25.4 / 16 else 1.0
            val start = shown - cx / pxPerMm
            val end = shown + cx / pxPerMm
            var i = floor(start / minor).toLong()
            val last = ceil(end / minor).toLong()
            while (i <= last) {
                val mm = i * minor
                val x = (cx + (mm - shown) * pxPerMm).toFloat()
                val (len, isLabel) = if (unit == LengthUnit.INCH) {
                    when {
                        i % 16 == 0L -> 0.55f to true
                        i % 8 == 0L -> 0.42f to false
                        i % 4 == 0L -> 0.32f to false
                        i % 2 == 0L -> 0.24f to false
                        else -> 0.16f to false
                    }
                } else {
                    when {
                        i % 10 == 0L -> 0.55f to true
                        i % 5 == 0L -> 0.38f to false
                        else -> 0.22f to false
                    }
                }
                drawLine(tickColor, Offset(x, 8f), Offset(x, 8f + (h - 16f) * len), strokeWidth = if (isLabel) 3f else 2f)
                if (isLabel) {
                    val text = if (unit == LengthUnit.INCH) "${i / 16}" else "${i / 10}"
                    val layout = measurer.measure(text, labelStyle)
                    drawText(layout, topLeft = Offset(x - layout.size.width / 2f, h - 16f - layout.size.height - 4f))
                }
                i++
            }
            // Where it should be.
            val ex = (cx + (expectedMm - shown) * pxPerMm).toFloat()
            if (ex in 0f..w) drawLine(expectedColor, Offset(ex, 8f), Offset(ex, h - 8f), strokeWidth = 3f,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            // Centre marker.
            drawLine(markerColor, Offset(cx, 0f), Offset(cx, h), strokeWidth = 5f)
            val tri = Path().apply { moveTo(cx - 14f, 0f); lineTo(cx + 14f, 0f); lineTo(cx, 18f); close() }
            drawPath(tri, markerColor)
        }
        Text(tr("Drag the ruler, or use the buttons. Dashed line = the right size."), style = CaptionStyle, textAlign = TextAlign.Center)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            StepButton("−${steps.bigLabel}", tr("Subtract {0}", steps.bigLabel), Modifier.weight(1f)) { emit(currentValue - steps.bigMm) }
            StepButton("−${steps.smallLabel}", tr("Subtract {0}", steps.smallLabel), Modifier.weight(1f)) { emit(currentValue - steps.smallMm) }
            StepButton("+${steps.smallLabel}", tr("Add {0}", steps.smallLabel), Modifier.weight(1f)) { emit(currentValue + steps.smallMm) }
            StepButton("+${steps.bigLabel}", tr("Add {0}", steps.bigLabel), Modifier.weight(1f)) { emit(currentValue + steps.bigMm) }
        }
    }
}

@Composable
private fun StepButton(text: String, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 56.dp).semantics { contentDescription = description },
        shape = MaterialTheme.shapes.medium,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 8.dp),
    ) { Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false) }
}

/** Typing happens in a dialog: dialogs always sit above the on-screen keyboard. */
@Composable
fun TypeValueDialog(title: String, unit: LengthUnit, initialMm: Double?, onDismiss: () -> Unit, onDone: (Double) -> Unit) {
    var text by remember {
        mutableStateOf(
            initialMm?.let {
                when (unit) {
                    LengthUnit.INCH -> LengthFormat.inchFraction(it / 25.4)
                    LengthUnit.MM -> localNumber(LengthFormat.trim(it, 1))
                    LengthUnit.CM -> localNumber(LengthFormat.trim(it / 10, 2))
                }
            } ?: "",
        )
    }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun submit() {
        val parsed = MeasurementParser.parse(text)
        val mm = parsed?.toMm(unit)
        if (mm == null || mm <= 0 || mm > 2000) {
            error = if (unit == LengthUnit.INCH) tr("Type a size like 2, 1 15/16 or 1.9") else tr("Type a size like 5 or 4.8")
        } else {
            onDone(mm)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it; error = null },
                    singleLine = true,
                    suffix = { Text(if (unit == LengthUnit.INCH) "in" else "cm") },
                    isError = error != null,
                    supportingText = { Text(error ?: if (unit == LengthUnit.INCH) tr("Fractions are fine: 1 15/16") else tr("Use cm, e.g. 4.85 (or type 48.5 mm)")) },
                    keyboardOptions = KeyboardOptions(keyboardType = if (unit == LengthUnit.INCH) KeyboardType.Text else KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        },
        confirmButton = { TextButton(onClick = ::submit, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("OK")) } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("Cancel")) } },
    )
}

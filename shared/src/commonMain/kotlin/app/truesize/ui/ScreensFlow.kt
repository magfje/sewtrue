package app.truesize.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.truesize.app.AppController
import app.truesize.app.UiState
import app.truesize.calibration.CalibrationMath
import app.truesize.calibration.CalibrationOutcome
import app.truesize.ipp.RasterFormat
import app.truesize.layout.PageFit
import app.truesize.layout.PrintPlanner
import app.truesize.paper.PaperSize
import app.truesize.platform.formatDate
import app.truesize.print.Backend
import app.truesize.print.DirectPrinter
import app.truesize.print.FormatPreference
import app.truesize.render.SheetKind
import app.truesize.units.LengthFormat
import app.truesize.units.LengthUnit

// ---------------------------------------------------------------- test print

@Composable
fun TestPrintScreen(c: AppController, s: UiState) {
    val sheet = remember(s.useCalibrationSheet, s.testPage, s.paper, s.source, s.profile, s.margins) {
        runCatching { c.testSheets(s, s.paper, s.correction).first() }.getOrNull()
    }
    StepScaffold(
        title = "Print a test page",
        onBack = { c.back() },
        flowStep = FlowStep.TEST,
        bottom = {
            BigButton("Print test page", c::printTestPage, icon = Icons.Rounded.Print)
            if (s.profile?.verified == true && s.source != null) SecondaryButton("Skip the test, use my saved size", c::skipToPrintAll)
        },
    ) {
        val profile = s.profile
        if (profile != null && profile.verified) {
            InfoCard(tone = Tone.GOOD, icon = Icons.Rounded.Check) {
                Text("Already checked on ${formatDate(profile.lastVerifiedMillis)}", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (profile.correction.isIdentity) "This printer printed at exactly the right size."
                    else "We're correcting this printer's size automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Body(
            if (s.useCalibrationSheet || s.source == null) "We'll print a sheet with long lines and a square. Afterwards you'll measure them with a ruler."
            else "We'll print one page of your pattern: the page with the test square. Afterwards you'll measure the square with a ruler.",
        )
        Text(
            if (s.usingSystemDialog) "Printing through the phone's print dialog. On the next screen, pick your printer and ${s.paper.displayName} paper."
            else "Printing directly to ${s.printerDisplayName} on ${s.paper.displayName} paper.",
            style = CaptionStyle,
        )
        if (s.source != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !s.useCalibrationSheet, onClick = { c.setUseCalibrationSheet(false) }, label = { Text("Pattern page") }, modifier = Modifier.heightIn(min = 48.dp))
                FilterChip(selected = s.useCalibrationSheet, onClick = { c.setUseCalibrationSheet(true) }, label = { Text("Our test sheet") }, modifier = Modifier.heightIn(min = 48.dp))
            }
            if (!s.useCalibrationSheet && s.source.pageCount > 1) {
                Text("Which page has the test square?", style = MaterialTheme.typography.titleMedium)
                PageStepper(s.testPage, s.source.pageCount, c::setTestPage)
            }
        }
        if (sheet != null) {
            CenteredIllustration { SheetPreview(c, sheet, if (s.usingSystemDialog) app.truesize.paper.Margins.TYPICAL else s.margins, maxWidth = 300.dp) }
            if (!s.margins.isBorderless) Text("Striped edges: your printer can't print there.", style = CaptionStyle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        if (!s.useCalibrationSheet && s.pageSizes.isNotEmpty()) {
            val fit = PrintPlanner.classify(s.pageSizes[s.testPage.coerceIn(0, s.pageSizes.lastIndex)], s.paper)
            if (fit == PageFit.TILED) Text("This page is large, so we'll print just the first piece of it as the test.", style = CaptionStyle)
        }
    }
}

@Composable
fun PageStepper(page: Int, count: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalIconButton(onClick = { onChange(page - 1) }, enabled = page > 0, modifier = Modifier.size(56.dp)) { Text("−", style = MaterialTheme.typography.headlineSmall) }
        Text("Page ${page + 1} of $count", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = "Page ${page + 1} of $count" })
        FilledTonalIconButton(onClick = { onChange(page + 1) }, enabled = page < count - 1, modifier = Modifier.size(56.dp)) { Text("+", style = MaterialTheme.typography.headlineSmall) }
    }
}

// ---------------------------------------------------------------- measure

@Composable
fun MeasureScreen(c: AppController, s: UiState) {
    val m = s.measure
    val t = s.lastTest
    var showForm by remember { mutableStateOf(false) }
    val onSheet = t?.calibrationSheet == true
    StepScaffold(
        title = if (onSheet) "Do the lines measure right?" else "Does the square measure right?",
        onBack = { c.back() },
        flowStep = FlowStep.MEASURE,
    ) {
        CenteredIllustration { MeasureIllustration(size = 150.dp) }
        Body(
            if (onSheet) "Lay a ruler along the long line across the page. It should be exactly ${m.expected} ${m.unit.label}."
            else "Measure the test square on the printed page with a ruler, from outside edge to outside edge.",
        )
        Button(
            onClick = c::itsCorrect,
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
            shape = MaterialTheme.shapes.large,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
        ) {
            Text("It's correct ✓", style = MaterialTheme.typography.titleLarge)
        }
        if (!showForm) {
            SecondaryButton("No, it's a bit off", { showForm = true }, icon = Icons.Rounded.Straighten)
        } else {
            HorizontalDivider()
            Text("Tell us what you measured", style = MaterialTheme.typography.titleLarge)
            UnitPicker(m.unit) { u -> c.updateMeasure { it.copy(unit = u) } }
            if (!onSheet) {
                OutlinedTextField(
                    m.expected, { v -> c.updateMeasure { it.copy(expected = v) } },
                    label = { Text("It should be (${m.unit.label})") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                )
                QuickValues(m.unit) { v -> c.updateMeasure { it.copy(expected = v) } }
            } else {
                Text("Should be: ${m.expected} ${m.unit.label}", style = MaterialTheme.typography.titleMedium)
            }
            MeasurementField(
                label = if (onSheet) "Line across measures (${m.unit.label})" else "Square is wide (${m.unit.label})",
                value = m.measuredWidth, unit = m.unit,
            ) { v -> c.updateMeasure { it.copy(measuredWidth = v) } }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(m.heightSameAsWidth, role = Role.Switch) { on -> c.updateMeasure { it.copy(heightSameAsWidth = on) } },
            ) {
                Text("Top to bottom is the same", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(m.heightSameAsWidth, onCheckedChange = null)
            }
            if (!m.heightSameAsWidth) {
                MeasurementField(
                    label = if (onSheet) "Line down measures (${m.unit.label})" else "Square is tall (${m.unit.label})",
                    value = m.measuredHeight, unit = m.unit,
                ) { v -> c.updateMeasure { it.copy(measuredHeight = v) } }
            }
            m.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
            BigButton("Fix the size", c::submitMeasurement)
        }
    }
}

@Composable
private fun QuickValues(unit: LengthUnit, onPick: (String) -> Unit) {
    val values = when (unit) {
        LengthUnit.CM -> listOf("3", "5", "10")
        LengthUnit.MM -> listOf("30", "50", "100")
        LengthUnit.INCH -> listOf("1", "2", "3", "4")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { v -> AssistChip(onClick = { onPick(v) }, label = { Text("$v ${unit.label}") }, modifier = Modifier.heightIn(min = 48.dp)) }
    }
}

/** Text field plus, for inches, fraction chips (1/16 … 15/16). */
@Composable
private fun MeasurementField(label: String, value: String, unit: LengthUnit, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(if (unit == LengthUnit.INCH) "e.g. 1 15/16" else "e.g. 4.8") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
    )
    if (unit == LengthUnit.INCH) {
        val whole = value.trim().split(' ', '-').firstOrNull()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: "0"
        Text("Add a fraction:", style = CaptionStyle)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("1/16", "1/8", "3/16", "1/4", "5/16", "3/8", "7/16", "1/2", "9/16", "5/8", "11/16", "3/4", "13/16", "7/8", "15/16").forEach { f ->
                AssistChip(onClick = { onChange(if (whole == "0") f else "$whole $f") }, label = { Text(f) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }
}

@Composable
fun SuspiciousDialog(c: AppController, s: UiState) {
    val sus = s.suspicious ?: return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { c.back() },
        icon = { Icon(Icons.Rounded.Warning, contentDescription = null) },
        title = { Text("That's a big difference") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(CalibrationMath.describeScales(sus.printerScaleX, sus.printerScaleY))
                Text("Printers don't usually get it that wrong. Which paper is in the printer?")
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                androidx.compose.material3.TextButton(onClick = { c.resolveSuspicious(PaperSize.A4) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("A4") }
                androidx.compose.material3.TextButton(onClick = { c.resolveSuspicious(PaperSize.LETTER) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("US Letter") }
                androidx.compose.material3.TextButton(onClick = { c.resolveSuspicious(null) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("I measured right, use it") }
            }
        },
    )
}

// ---------------------------------------------------------------- result

@Composable
fun ResultScreen(c: AppController, s: UiState) {
    val outcome = s.outcome
    StepScaffold(
        title = "All set",
        onBack = { c.back() },
        flowStep = FlowStep.MEASURE,
        bottom = {
            if (s.source != null) BigButton("Print my pattern", c::goPrintAll, icon = Icons.Rounded.Print)
            if (outcome is CalibrationOutcome.Corrected) SecondaryButton("Print the test again to check", c::printTestAgain)
            if (s.source == null) SecondaryButton("Done", c::goHome)
        },
    ) {
        CenteredIllustration { SuccessIllustration() }
        Text(
            if (outcome != null) CalibrationMath.describe(outcome) else "Saved.",
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Text(
            when (outcome) {
                is CalibrationOutcome.Corrected -> "From now on we'll make pages slightly ${if (outcome.printerScaleX < 1) "bigger" else "smaller"} for ${s.lastTest?.printerName ?: "this printer"}, so they come out right. Printing the test once more is a good idea."
                else -> "We'll remember this for ${s.lastTest?.printerName ?: "this printer"} with ${s.lastTest?.paper?.displayName ?: s.paper.displayName} paper."
            },
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ---------------------------------------------------------------- print all

@Composable
fun PrintAllScreen(c: AppController, s: UiState) {
    val plans = s.pagePlans
    val count = s.source?.pageCount ?: 0
    StepScaffold(
        title = "Print your pattern",
        onBack = { c.back() },
        flowStep = FlowStep.PRINT,
        bottom = {
            BigButton(
                if (plans == null) "Getting pages ready…" else "Print ${s.totalSheets} sheet${if (s.totalSheets == 1) "" else "s"}",
                c::printAll, enabled = plans != null && s.totalSheets > 0, icon = Icons.Rounded.Print,
            )
        },
    ) {
        Body("${s.doc?.name ?: "Your pattern"} · $count page${if (count == 1) "" else "s"} · ${s.paper.displayName} paper")
        OutlinedTextField(
            s.pageSelection, c::setPageSelection,
            label = { Text("Pages to print") }, placeholder = { Text("All pages (or e.g. 1-3, 5)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        if (!s.correction.isIdentity) {
            InfoCard(tone = Tone.GOOD, icon = Icons.Rounded.Check) {
                Text("Size correction is on", style = MaterialTheme.typography.titleMedium)
                Text("We're making up for your printer's ${LengthFormat.percent(1 / s.correction.scaleX - 1)} difference.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (plans == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(28.dp))
                Text("Looking at your pages…", style = MaterialTheme.typography.bodyLarge)
            }
        } else if (plans.isEmpty()) {
            Text("Those pages don't exist. Try something like 1-3, 5.", color = MaterialTheme.colorScheme.error)
        } else {
            val tiled = plans.filter { it.fit == PageFit.TILED }
            val cropped = plans.filter { it.fit == PageFit.CROPPED }
            if (tiled.isNotEmpty()) {
                InfoCard(tone = Tone.ACCENT) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TilesIllustration(size = 72.dp)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("Big pages will be split up", style = MaterialTheme.typography.titleMedium)
                            tiled.forEach { p ->
                                val printed = p.sheets.count { it.kind == SheetKind.TILE }
                                Text(
                                    "Page ${p.pageIndex + 1}: $printed sheets" + (if (p.skippedTiles > 0) " (${p.skippedTiles} empty ones skipped)" else "") + ", plus a map",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Text("Line up the crosses and tape along the dashed lines.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (cropped.isNotEmpty()) {
                val worst = cropped.maxOf { maxOf(it.cropX, it.cropY) }
                InfoCard(tone = Tone.WARN, icon = Icons.Rounded.Warning) {
                    Text("Some pages are a bit bigger than ${s.paper.displayName}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "We keep them at 100% and centred, so about ${LengthFormat.trim(worst, 0)} mm is cut off at the edges of " +
                            cropped.joinToString { "page ${it.pageIndex + 1}" }.take(80) + ". Check the preview below.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Text("Preview", style = MaterialTheme.typography.titleMedium)
            val previewSheets = plans.flatMap { it.sheets }.take(6)
            previewSheets.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { sheet ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            SheetPreview(c, sheet, if (sheet.kind == SheetKind.MAP) app.truesize.paper.Margins.NONE else s.margins, description = "Preview: ${sheet.label}")
                            Text(sheet.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    if (row.size == 1) Box(Modifier.weight(1f))
                }
            }
            if (s.totalSheets > previewSheets.size) Text("…and ${s.totalSheets - previewSheets.size} more", style = CaptionStyle)
        }
    }
}

// ---------------------------------------------------------------- done

@Composable
fun DoneScreen(c: AppController, s: UiState) {
    StepScaffold(
        title = "Sent!",
        onBack = null,
        bottom = { BigButton("Print another pattern", c::goHome) },
    ) {
        CenteredIllustration { SuccessIllustration(size = 180.dp) }
        Text(
            if (s.doneCompleted) "Your pattern has been printed." else "Your pattern is on its way to the printer.",
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Every page is at its true size. Before cutting, it's worth a quick check of the test square on the printed pages.",
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        if (s.pagePlans?.any { it.fit == PageFit.TILED } == true) {
            InfoCard(tone = Tone.ACCENT, icon = Icons.Rounded.Info) {
                Text("Putting the big pages together", style = MaterialTheme.typography.titleMedium)
                Text("Start with the map sheet. Lay the pieces out by their labels (A1, A2…), overlap them so the crosses line up, and tape along the dashed lines.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- advanced

@Composable
fun AdvancedScreen(c: AppController, s: UiState) {
    var showAdd by remember { mutableStateOf(false) }
    StepScaffold(title = "Advanced", onBack = { c.back() }) {
        Text("For curious people and tricky printers. You don't need any of this normally.", style = CaptionStyle)

        SettingSwitch("Always use the phone's print dialog", "Skip printing directly. Use this if direct printing fails.", s.prefs.forceSystemDialog, c::setForceSystemDialog)
        SettingSwitch("Borderless when possible", "Print to the very edge if the printer can. Some printers enlarge borderless prints slightly; the test page will show it.", s.prefs.borderless, c::setBorderless)
        SettingSwitch("High quality (600 dpi)", "Sharper, but slower to prepare and send.", s.prefs.highQuality, c::setHighQuality)
        SettingSwitch("Use wallpaper colours (Material You)", "Instead of TrueSize's own colours.", s.prefs.useMaterialYou, c::setMaterialYou)

        Text("Page format sent to the printer", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(FormatPreference.AUTO to "Automatic", FormatPreference.URF to "Apple raster", FormatPreference.PWG to "PWG raster").forEach { (f, label) ->
                FilterChip(selected = s.prefs.formatPreference == f, onClick = { c.setFormatPreference(f) }, label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }

        HorizontalDivider()
        Text("Printer", style = MaterialTheme.typography.titleMedium)
        SecondaryButton("Add printer by IP address", { showAdd = true })
        s.selectedPrinter?.let { printer ->
            SecondaryButton("Show details for ${printer.name}", c::loadPrinterDetails)
        }
        s.caps?.let { caps ->
            InfoCard {
                @Composable fun line(k: String, v: String?) = Text("$k: ${v ?: "—"}", style = MaterialTheme.typography.bodyMedium)
                Text(caps.makeAndModel ?: "Printer", style = MaterialTheme.typography.titleMedium)
                line("Address", s.selectedPrinter?.uri)
                line("State", caps.friendlyState())
                line("Formats", caps.documentFormats.joinToString())
                line("Actual-size switch (print-scaling)", caps.printScalingSupported.joinToString())
                line("Raster resolutions", (caps.pwgRasterResolutions.map { "${it.x}" } + caps.urfResolutions.map { "$it" }).distinct().joinToString() + " dpi")
                line("URF", caps.urfSupported.joinToString())
                line("Paper", caps.knownPapers().joinToString { it.displayName })
                line("Borderless ${s.paper.displayName}", if (caps.supportsBorderless(s.paper)) "yes" else "no")
                val mg = caps.marginsFor(s.paper)
                line("Margins ${s.paper.displayName}", "top ${mg.top} · bottom ${mg.bottom} · left ${mg.left} · right ${mg.right} mm")
                s.directPlan?.let { p ->
                    line("We will send", "${if (p.format == RasterFormat.URF) "Apple raster (URF)" else "PWG raster"}, ${p.dpi} dpi, ${p.colorSpace.name.lowercase()}${if (p.borderless) ", borderless" else ""}")
                }
            }
        }

        HorizontalDivider()
        Text("Calibration", style = MaterialTheme.typography.titleMedium)
        val profiles = remember(s.profile) { c.profiles.all() }
        if (profiles.isEmpty()) Text("No printers calibrated yet.", style = CaptionStyle)
        profiles.forEach { p ->
            InfoCard {
                Text("${p.printerName} · ${PaperSize.byId(p.paperId)?.displayName ?: p.paperId}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Across ×${LengthFormat.trim(p.scaleX, 4)}, down ×${LengthFormat.trim(p.scaleY, 4)} · " +
                        "${if (p.backend == Backend.DIRECT.name) "direct" else "print dialog"}${if (p.borderless) ", borderless" else ""} · ${formatDate(p.lastVerifiedMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                QuietButton("Reset", { c.resetCalibration(p.printerId) })
            }
        }
        if (profiles.isNotEmpty()) SecondaryButton("Reset all calibration", { c.resetCalibration(null) })
        Text("TrueSize 1.0 · PDF engine: PDFium (BSD licence)", style = CaptionStyle)
    }
    if (showAdd) AddPrinterDialog(onDismiss = { showAdd = false }, onAdd = { addr -> c.addManualPrinter(addr) { ok -> if (ok) showAdd = false } })
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = CaptionStyle)
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Suppress("unused")
private val keepDirect = DirectPrinter::class
@Suppress("unused")
private val spacer = Modifier.width(0.dp)

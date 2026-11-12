package app.truesize.ui

import app.truesize.i18n.tr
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
        title = tr("Print a test page"),
        onBack = { c.back() },
        flowStep = FlowStep.TEST,
        bottom = {
            BigButton(tr("Print test page"), c::printTestPage, icon = Icons.Rounded.Print)
            if (s.profile?.verified == true && s.source != null) SecondaryButton(tr("Skip the test, use my saved size"), c::skipToPrintAll)
        },
    ) {
        val profile = s.profile
        if (profile != null && profile.verified) {
            InfoCard(tone = Tone.GOOD, icon = Icons.Rounded.Check) {
                Text(tr("Already checked on {0}", formatDate(profile.lastVerifiedMillis)), style = MaterialTheme.typography.titleMedium)
                Text(
                    if (profile.correction.isIdentity) tr("This printer printed at exactly the right size.")
                    else tr("We're correcting this printer's size automatically."),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Body(
            if (s.useCalibrationSheet || s.source == null) tr("We'll print a sheet with long lines and a square. Afterwards you'll measure them with a ruler.")
            else tr("We'll print one page of your pattern: the page with the test square. Afterwards you'll measure the square with a ruler."),
        )
        Text(
            if (s.usingSystemDialog) tr("Printing through the phone's print dialog. On the next screen, pick your printer and {0} paper.", s.paper.displayName)
            else tr("Printing directly to {0} on {1} paper.", s.printerDisplayName, s.paper.displayName),
            style = CaptionStyle,
        )
        if (s.source != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !s.useCalibrationSheet, onClick = { c.setUseCalibrationSheet(false) }, label = { Text(tr("Pattern page")) }, modifier = Modifier.heightIn(min = 48.dp))
                FilterChip(selected = s.useCalibrationSheet, onClick = { c.setUseCalibrationSheet(true) }, label = { Text(tr("Our test sheet")) }, modifier = Modifier.heightIn(min = 48.dp))
            }
            if (!s.useCalibrationSheet && s.source.pageCount > 1) {
                Text(tr("Which page has the test square?"), style = MaterialTheme.typography.titleMedium)
                PageStepper(s.testPage, s.source.pageCount, c::setTestPage)
            }
        }
        if (sheet != null) {
            CenteredIllustration { SheetPreview(c, sheet, if (s.usingSystemDialog) app.truesize.paper.Margins.TYPICAL else s.margins, maxWidth = 300.dp) }
            if (!s.margins.isBorderless) Text(tr("Striped edges: your printer can't print there."), style = CaptionStyle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        if (!s.useCalibrationSheet && s.pageSizes.isNotEmpty()) {
            val fit = PrintPlanner.classify(s.pageSizes[s.testPage.coerceIn(0, s.pageSizes.lastIndex)], s.paper)
            if (fit == PageFit.TILED) Text(tr("This page is large, so we'll print just the first piece of it as the test."), style = CaptionStyle)
        }
    }
}

@Composable
fun PageStepper(page: Int, count: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalIconButton(onClick = { onChange(page - 1) }, enabled = page > 0, modifier = Modifier.size(56.dp)) { Text("−", style = MaterialTheme.typography.headlineSmall) }
        Text(tr("Page {0} of {1}", page + 1, count), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = tr("Page {0} of {1}", page + 1, count) })
        FilledTonalIconButton(onClick = { onChange(page + 1) }, enabled = page < count - 1, modifier = Modifier.size(56.dp)) { Text("+", style = MaterialTheme.typography.headlineSmall) }
    }
}

@Composable
fun SuspiciousDialog(c: AppController, s: UiState) {
    val sus = s.suspicious ?: return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { c.back() },
        icon = { Icon(Icons.Rounded.Warning, contentDescription = null) },
        title = { Text(tr("That's a big difference")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(CalibrationMath.describeScales(sus.printerScaleX, sus.printerScaleY))
                Text(tr("Printers don't usually get it that wrong. Which paper is in the printer?"))
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                androidx.compose.material3.TextButton(onClick = { c.resolveSuspicious(PaperSize.A4) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("A4") }
                androidx.compose.material3.TextButton(onClick = { c.resolveSuspicious(PaperSize.LETTER) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("US Letter")) }
                androidx.compose.material3.TextButton(onClick = { c.resolveSuspicious(null) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr("I measured right, use it")) }
            }
        },
    )
}

// ---------------------------------------------------------------- result

@Composable
fun ResultScreen(c: AppController, s: UiState) {
    val outcome = s.outcome
    StepScaffold(
        title = tr("All set"),
        onBack = { c.back() },
        flowStep = FlowStep.MEASURE,
        bottom = {
            if (s.source != null) BigButton(tr("Print my pattern"), c::goPrintAll, icon = Icons.Rounded.Print)
            if (outcome is CalibrationOutcome.Corrected) SecondaryButton(tr("Print the test again to check"), c::printTestAgain)
            if (s.source == null) SecondaryButton(tr("Done"), c::goHome)
        },
    ) {
        CenteredIllustration { SuccessIllustration() }
        Text(
            if (outcome != null) CalibrationMath.describe(outcome) else tr("Saved."),
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Text(
            when (outcome) {
                is CalibrationOutcome.Corrected -> if (outcome.printerScaleX < 1) tr("From now on we'll make pages slightly bigger for {0}, so they come out right. Printing the test once more is a good idea.", s.lastTest?.printerName ?: tr("this printer"))
                    else tr("From now on we'll make pages slightly smaller for {0}, so they come out right. Printing the test once more is a good idea.", s.lastTest?.printerName ?: tr("this printer"))
                else -> tr("We'll remember this for {0} with {1} paper.", s.lastTest?.printerName ?: tr("this printer"), s.lastTest?.paper?.displayName ?: s.paper.displayName)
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
        title = tr("Print your pattern"),
        onBack = { c.back() },
        flowStep = FlowStep.PRINT,
        bottom = {
            BigButton(
                if (plans == null) tr("Getting pages ready…") else if (s.totalSheets == 1) tr("Print 1 sheet") else tr("Print {0} sheets", s.totalSheets),
                c::printAll, enabled = plans != null && s.totalSheets > 0, icon = Icons.Rounded.Print,
            )
        },
    ) {
        Body(listOf(s.doc?.name ?: tr("Your pattern"), if (count == 1) tr("1 page") else tr("{0} pages", count), tr("{0} paper", s.paper.displayName)).joinToString(" · "))
        OutlinedTextField(
            s.pageSelection, c::setPageSelection,
            label = { Text(tr("Pages to print")) }, placeholder = { Text(tr("All pages (or e.g. 1-3, 5)")) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        if (!s.correction.isIdentity) {
            InfoCard(tone = Tone.GOOD, icon = Icons.Rounded.Check) {
                Text(tr("Size correction is on"), style = MaterialTheme.typography.titleMedium)
                Text(tr("We're making up for your printer's {0} difference.", app.truesize.i18n.localNumber(LengthFormat.percent(1 / s.correction.scaleX - 1))), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (plans == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(28.dp))
                Text(tr("Looking at your pages…"), style = MaterialTheme.typography.bodyLarge)
            }
        } else if (plans.isEmpty()) {
            Text(tr("Those pages don't exist. Try something like 1-3, 5."), color = MaterialTheme.colorScheme.error)
        } else {
            val tiled = plans.filter { it.fit == PageFit.TILED }
            val cropped = plans.filter { it.fit == PageFit.CROPPED }
            if (tiled.isNotEmpty()) {
                InfoCard(tone = Tone.ACCENT) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TilesIllustration(size = 72.dp)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(tr("Big pages will be split up"), style = MaterialTheme.typography.titleMedium)
                            tiled.forEach { p ->
                                val printed = p.sheets.count { it.kind == SheetKind.TILE }
                                Text(
                                    if (p.skippedTiles > 0) tr("Page {0}: {1} sheets plus a map ({2} empty ones skipped)", p.pageIndex + 1, printed, p.skippedTiles)
                                    else tr("Page {0}: {1} sheets plus a map", p.pageIndex + 1, printed),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Text(tr("Line up the crosses and tape along the dashed lines."), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (cropped.isNotEmpty()) {
                val worst = cropped.maxOf { maxOf(it.cropX, it.cropY) }
                InfoCard(tone = Tone.WARN, icon = Icons.Rounded.Warning) {
                    Text(tr("Some pages are a bit bigger than {0}", s.paper.displayName), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr("We keep them at 100% and centred, so about {0} mm is cut off at the edges of page {1}. Check the preview below.", LengthFormat.trim(worst, 0), cropped.joinToString { "${it.pageIndex + 1}" }.take(80)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Text(tr("Preview"), style = MaterialTheme.typography.titleMedium)
            val previewSheets = plans.flatMap { it.sheets }.take(6)
            previewSheets.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { sheet ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            SheetPreview(c, sheet, if (sheet.kind == SheetKind.MAP) app.truesize.paper.Margins.NONE else s.margins, description = tr("Preview: {0}", sheet.label))
                            Text(sheet.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    if (row.size == 1) Box(Modifier.weight(1f))
                }
            }
            if (s.totalSheets > previewSheets.size) Text(tr("…and {0} more", s.totalSheets - previewSheets.size), style = CaptionStyle)
        }
    }
}

// ---------------------------------------------------------------- done

@Composable
fun DoneScreen(c: AppController, s: UiState) {
    StepScaffold(
        title = tr("Sent!"),
        onBack = null,
        bottom = { BigButton(tr("Print another pattern"), c::goHome) },
    ) {
        CenteredIllustration { SuccessIllustration(size = 180.dp) }
        Text(
            if (s.doneCompleted) tr("Your pattern has been printed.") else tr("Your pattern is on its way to the printer."),
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Text(
            tr("Every page is at its true size. Before cutting, it's worth a quick check of the test square on the printed pages."),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        if (s.pagePlans?.any { it.fit == PageFit.TILED } == true) {
            InfoCard(tone = Tone.ACCENT, icon = Icons.Rounded.Info) {
                Text(tr("Putting the big pages together"), style = MaterialTheme.typography.titleMedium)
                Text(tr("Start with the map sheet. Lay the pieces out by their labels (A1, A2…), overlap them so the crosses line up, and tape along the dashed lines."), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- advanced

@Composable
fun AdvancedScreen(c: AppController, s: UiState) {
    var showAdd by remember { mutableStateOf(false) }
    StepScaffold(title = tr("Advanced"), onBack = { c.back() }) {
        Text(tr("For curious people and tricky printers. You don't need any of this normally."), style = CaptionStyle)

        SettingSwitch(tr("Always use the phone's print dialog"), tr("Skip printing directly. Use this if direct printing fails."), s.prefs.forceSystemDialog, c::setForceSystemDialog)
        SettingSwitch(tr("Borderless when possible"), tr("Print to the very edge if the printer can. Some printers enlarge borderless prints slightly; the test page will show it."), s.prefs.borderless, c::setBorderless)
        SettingSwitch(tr("High quality (600 dpi)"), tr("Sharper, but slower to prepare and send."), s.prefs.highQuality, c::setHighQuality)

        Text(tr("Page format sent to the printer"), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(FormatPreference.AUTO to tr("Automatic"), FormatPreference.URF to tr("Apple raster"), FormatPreference.PWG to tr("PWG raster")).forEach { (f, label) ->
                FilterChip(selected = s.prefs.formatPreference == f, onClick = { c.setFormatPreference(f) }, label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }

        HorizontalDivider()
        Text(tr("Printer"), style = MaterialTheme.typography.titleMedium)
        SecondaryButton(tr("Add printer by IP address"), { showAdd = true })
        s.selectedPrinter?.let { printer ->
            SecondaryButton(tr("Show details for {0}", printer.name), c::loadPrinterDetails)
        }
        s.caps?.let { caps ->
            InfoCard {
                @Composable fun line(k: String, v: String?) = Text("$k: ${v ?: "—"}", style = MaterialTheme.typography.bodyMedium)
                Text(caps.makeAndModel ?: tr("Printer"), style = MaterialTheme.typography.titleMedium)
                line(tr("Address"), s.selectedPrinter?.uri)
                line(tr("State"), caps.friendlyState())
                line(tr("Formats"), caps.documentFormats.joinToString())
                line(tr("Actual-size switch (print-scaling)"), caps.printScalingSupported.joinToString())
                line(tr("Raster resolutions"), (caps.pwgRasterResolutions.map { "${it.x}" } + caps.urfResolutions.map { "$it" }).distinct().joinToString() + " dpi")
                line(tr("URF"), caps.urfSupported.joinToString())
                line(tr("Paper"), caps.knownPapers().joinToString { it.displayName })
                line(tr("Borderless {0}", s.paper.displayName), if (caps.supportsBorderless(s.paper)) tr("yes") else tr("no"))
                val mg = caps.marginsFor(s.paper)
                line(tr("Margins {0}", s.paper.displayName), tr("top {0} · bottom {1} · left {2} · right {3} mm", mg.top, mg.bottom, mg.left, mg.right))
                s.directPlan?.let { p ->
                    line(tr("We will send"), listOfNotNull(if (p.format == RasterFormat.URF) "Apple raster (URF)" else "PWG raster", "${p.dpi} dpi", if (p.colorSpace == app.truesize.raster.ColorSpace.SRGB) tr("colour") else tr("grey"), if (p.borderless) tr("borderless") else null).joinToString(", "))
                }
            }
        }

        HorizontalDivider()
        Text(tr("Calibration"), style = MaterialTheme.typography.titleMedium)
        val profiles = remember(s.profile) { c.profiles.all() }
        if (profiles.isEmpty()) Text(tr("No printers calibrated yet."), style = CaptionStyle)
        profiles.forEach { p ->
            InfoCard {
                Text("${p.printerName} · ${PaperSize.byId(p.paperId)?.displayName ?: p.paperId}", style = MaterialTheme.typography.titleMedium)
                Text(
                    tr("Across ×{0}, down ×{1} · ", LengthFormat.trim(p.scaleX, 4), LengthFormat.trim(p.scaleY, 4)) +
                        "${if (p.backend == Backend.DIRECT.name) tr("direct") else tr("print dialog")}${if (p.borderless) ", " + tr("borderless") else ""} · ${formatDate(p.lastVerifiedMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                QuietButton(tr("Reset"), { c.resetCalibration(p.printerId) })
            }
        }
        if (profiles.isNotEmpty()) SecondaryButton(tr("Reset all calibration"), { c.resetCalibration(null) })
        Text(tr("TrueSize 1.2 · PDF engine: PDFium (BSD licence)"), style = CaptionStyle)
    }
    if (showAdd) AddPrinterDialog(onDismiss = { showAdd = false }, onAdd = { addr -> c.addManualPrinter(addr) { ok -> if (ok) showAdd = false } })
}

@Composable
fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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

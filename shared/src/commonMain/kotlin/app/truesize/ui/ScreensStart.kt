package app.truesize.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.truesize.app.AppController
import app.truesize.app.SYSTEM_PRINTER_ID
import app.truesize.app.UiState
import app.truesize.layout.PageFit
import app.truesize.layout.PrintPlanner
import app.truesize.paper.PaperSize
import app.truesize.platform.formatDate
import app.truesize.units.LengthFormat
import app.truesize.units.LengthUnit
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- onboarding

private data class OnboardingCard(val title: String, val text: String, val art: @Composable () -> Unit)

@Composable
fun OnboardingScreen(c: AppController, s: UiState) {
    val cards = listOf(
        OnboardingCard("Patterns at their true size", "Phones often shrink pages a little when printing. For sewing, even 4% matters. TrueSize prints every page at exactly 100%.") { PatternIllustration(size = 220.dp) },
        OnboardingCard("Straight to your printer", "We talk to your Wi-Fi printer directly (Canon PIXMA, MAXIFY and most others) and ask it not to resize anything.") { PrinterIllustration(size = 220.dp) },
        OnboardingCard("Check once with a ruler", "Print one test page and measure the square. If it's off, tell us the number and we'll fix it for every print after.") { MeasureIllustration(size = 220.dp) },
    )
    var setupPaper by remember { mutableStateOf(s.prefs.defaultPaper) }
    var setupImperial by remember { mutableStateOf(s.prefs.imperial) }
    // The last page is the setup card.
    val pageCount = cards.size + 1
    val pager = rememberPagerState { pageCount }
    val scope = rememberCoroutineScope()
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                // Skip jumps to the setup card: the defaults matter.
                if (pager.currentPage < pageCount - 1) QuietButton("Skip", { scope.launch { pager.animateScrollToPage(pageCount - 1) } })
            }
            HorizontalPager(pager, Modifier.weight(1f)) { page ->
                if (page == cards.size) {
                    SetupCard(setupPaper, { setupPaper = it }, setupImperial, { setupImperial = it })
                    return@HorizontalPager
                }
                val card = cards[page]
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    card.art()
                    Spacer(Modifier.height(28.dp))
                    Text(card.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Text(card.text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center) {
                repeat(pageCount) { i ->
                    Box(
                        Modifier.padding(4.dp).size(if (i == pager.currentPage) 12.dp else 8.dp).background(
                            if (i == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape,
                        ),
                    )
                }
            }
            val last = pager.currentPage == pageCount - 1
            BigButton(if (last) "Save and start" else "Next", {
                if (last) c.finishSetup(setupPaper, setupImperial) else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            })
        }
    }
}

// ---------------------------------------------------------------- home

@Composable
fun HomeScreen(c: AppController, s: UiState, onPickFile: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    StepScaffold(
        title = "TrueSize",
        onBack = null,
        actions = {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, contentDescription = "More options") }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; c.openSettings() })
                    DropdownMenuItem(text = { Text("Show the intro again") }, onClick = { menu = false; c.showOnboarding() })
                }
            }
        },
    ) {
        CenteredIllustration { PatternIllustration(size = 220.dp) }
        Text("Print your pattern at exactly the right size", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text(
            "Open a PDF pattern or a picture. We'll help you print a test page, check the square, and then print everything at true size.",
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
        )
        BigButton("Pick your pattern", onPickFile, icon = Icons.Rounded.FolderOpen)
        SecondaryButton("Just check my printer", c::startCalibrationOnly, icon = Icons.Rounded.Straighten)
        val profiles = remember(s.profile) { c.profiles.all() }
        if (profiles.isNotEmpty()) {
            InfoCard(tone = Tone.GOOD, icon = Icons.Rounded.CheckCircle) {
                Text("Calibrated printers", style = MaterialTheme.typography.titleMedium)
                profiles.forEach { p ->
                    val paper = PaperSize.byId(p.paperId)?.displayName ?: p.paperId
                    Text("${p.printerName} · $paper · checked ${formatDate(p.lastVerifiedMillis)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(
            "Tip: you can also share a PDF to TrueSize from your email or downloads.",
            style = CaptionStyle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ---------------------------------------------------------------- image size

@Composable
fun ImageSizeScreen(c: AppController, s: UiState) {
    val info = s.doc?.imageInfo
    StepScaffold(
        title = "How big is it?",
        onBack = { c.back() },
        flowStep = FlowStep.PATTERN,
        bottom = { BigButton("Continue", c::confirmImageSize, enabled = c.imageWidthMm(s) != null) },
    ) {
        Body("A picture doesn't know its real size. Tell us how wide it should be when printed.")
        if (info != null) Text("Picture: ${info.widthPx} × ${info.heightPx} pixels", style = CaptionStyle)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !s.imageByDpi, onClick = { c.setImageByDpi(false) }, label = { Text("Width") }, modifier = Modifier.heightIn(min = 48.dp))
            FilterChip(selected = s.imageByDpi, onClick = { c.setImageByDpi(true) }, label = { Text("DPI (dots per inch)") }, modifier = Modifier.heightIn(min = 48.dp))
        }
        if (!s.imageByDpi) {
            UnitPicker(s.imageUnit, c::setImageUnit)
            OutlinedTextField(
                s.imageWidth, c::setImageWidth,
                label = { Text("Printed width (${s.imageUnit.label})") },
                placeholder = { Text(if (s.imageUnit == LengthUnit.INCH) "e.g. 8 1/2" else "e.g. 21") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            )
        } else {
            OutlinedTextField(
                s.imageDpi, c::setImageDpi, label = { Text("DPI") }, placeholder = { Text("e.g. 300") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Text("Scanned patterns are often 300 DPI. The pattern instructions may say.", style = CaptionStyle)
        }
        c.imageWidthMm(s)?.let { w ->
            val h = if (info != null) w * info.heightPx / info.widthPx else 0.0
            InfoCard(tone = Tone.GOOD) {
                Text("It will print at ${LengthFormat.format(w, s.imageUnit)} × ${LengthFormat.format(h, s.imageUnit)}", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
fun UnitPicker(unit: LengthUnit, onChange: (LengthUnit) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(LengthUnit.CM to "cm", LengthUnit.MM to "mm", LengthUnit.INCH to "inches").forEach { (u, label) ->
            FilterChip(
                selected = unit == u, onClick = { onChange(u) }, label = { Text(label, style = MaterialTheme.typography.titleMedium) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- layers

@Composable
fun LayersScreen(c: AppController, s: UiState) {
    val layers = s.doc?.layers ?: emptyList()
    StepScaffold(
        title = "Choose your sizes",
        onBack = { c.back() },
        flowStep = FlowStep.PATTERN,
        bottom = { BigButton("Continue with ${s.selectedLayers.size} selected", c::confirmLayers, enabled = s.selectedLayers.isNotEmpty()) },
    ) {
        Body("This pattern has its sizes on separate layers. Tick only the sizes you need: less ink, and the lines are easier to follow.")
        Text("Keep layers like \"Info\" or \"Text\" ticked — they hold labels and the test square.", style = CaptionStyle)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietButton("Select all", { c.setAllLayers(true) })
            QuietButton("Clear", { c.setAllLayers(false) })
        }
        layers.forEach { layer ->
            val checked = layer.ref in s.selectedLayers
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { c.toggleLayer(layer.ref) },
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.width(12.dp))
                    Text(layer.name, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- printer

@Composable
fun PrinterScreen(c: AppController, s: UiState) {
    var showAdd by remember { mutableStateOf(false) }
    StepScaffold(
        title = "Choose your printer",
        onBack = { c.back() },
        flowStep = FlowStep.PRINTER,
        actions = {
            IconButton(onClick = c::refreshPrinters, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Refresh, contentDescription = "Search again") }
        },
        bottom = { BigButton("Continue", c::continueFromPrinter, enabled = s.selectedPrinterId != null) },
    ) {
        if (s.printers.isEmpty()) {
            InfoCard(icon = Icons.Rounded.WifiFind) {
                Text(if (s.searching) "Looking for printers on your Wi-Fi…" else "No printers found yet", style = MaterialTheme.typography.titleMedium)
                Text("Make sure the printer is switched on and connected to the same Wi-Fi as this phone. This can take a few seconds.", style = MaterialTheme.typography.bodyMedium)
                if (s.searching) CircularProgressIndicator(Modifier.size(28.dp).padding(top = 4.dp))
            }
        } else {
            Text(if (s.searching) "Printers on your Wi-Fi (still looking…)" else "Printers on your Wi-Fi", style = MaterialTheme.typography.titleMedium)
        }
        s.printers.forEach { p ->
            ChoiceCard(
                title = p.name,
                subtitle = listOfNotNull(p.makeAndModel?.takeIf { it != p.name }, if (p.manual) "Added by address ${p.host}" else null).joinToString(" · ").ifEmpty { null },
                selected = s.selectedPrinterId == p.id,
                onSelect = { c.selectPrinter(p.id) },
                icon = Icons.Rounded.Print,
                badge = if (p.isCanon) "Canon" else null,
                trailing = if (p.manual) ({
                    IconButton(onClick = { c.removeManualPrinter(p.id) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Forget ${p.name}")
                    }
                }) else null,
            )
        }
        SecondaryButton("Printer not listed? Add it by address", { showAdd = true }, icon = Icons.Rounded.Add)
        ChoiceCard(
            title = "Use the phone's print dialog",
            subtitle = "Works with any printer app. It may shrink pages, so we'll measure and correct.",
            selected = s.selectedPrinterId == SYSTEM_PRINTER_ID,
            onSelect = { c.selectPrinter(SYSTEM_PRINTER_ID) },
            icon = Icons.Rounded.PhoneAndroid,
        )

        Spacer(Modifier.height(4.dp))
        Text("Paper in the printer", style = MaterialTheme.typography.titleMedium)
        PaperPicker(s.paper, c::selectPaper)
        if (s.pageSizes.isNotEmpty()) PaperMismatchHint(s)
    }
    if (showAdd) AddPrinterDialog(onDismiss = { showAdd = false }, onAdd = { addr -> c.addManualPrinter(addr) { ok -> if (ok) showAdd = false } })
}

@Composable
fun PaperPicker(paper: PaperSize, onSelect: (PaperSize) -> Unit) {
    var more by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(PaperSize.A4, PaperSize.LETTER).forEach { p ->
            FilterChip(selected = paper == p, onClick = { onSelect(p) }, label = { Text(p.displayName, style = MaterialTheme.typography.titleMedium) }, modifier = Modifier.heightIn(min = 48.dp))
        }
        Box {
            val other = paper != PaperSize.A4 && paper != PaperSize.LETTER
            FilterChip(selected = other, onClick = { more = true }, label = { Text(if (other) paper.displayName else "Other…", style = MaterialTheme.typography.titleMedium) }, modifier = Modifier.heightIn(min = 48.dp))
            DropdownMenu(more, onDismissRequest = { more = false }) {
                PaperSize.HOME.filter { it != PaperSize.A4 && it != PaperSize.LETTER }.forEach { p ->
                    DropdownMenuItem(text = { Text(p.displayName) }, onClick = { more = false; onSelect(p) })
                }
            }
        }
    }
}

@Composable
private fun PaperMismatchHint(s: UiState) {
    val first = s.pageSizes.first()
    val fit = PrintPlanner.classify(first, s.paper)
    val pageName = PaperSize.match(first)?.displayName ?: "${LengthFormat.trim(first.width, 0)} × ${LengthFormat.trim(first.height, 0)} mm"
    when (fit) {
        PageFit.CROPPED -> InfoCard(tone = Tone.WARN) {
            Text("The pattern is $pageName, your paper is ${s.paper.displayName}", style = MaterialTheme.typography.titleMedium)
            Text("We'll keep it at 100% and centre it, so a few millimetres at the edges get cut off. That's usually just the margin.", style = MaterialTheme.typography.bodyMedium)
        }
        PageFit.TILED -> InfoCard(tone = Tone.ACCENT) {
            Text("Big pattern pages ($pageName)", style = MaterialTheme.typography.titleMedium)
            Text("We'll split them onto ${s.paper.displayName} sheets with overlap and marks so you can tape them together.", style = MaterialTheme.typography.bodyMedium)
        }
        else -> {}
    }
}

@Composable
fun AddPrinterDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add printer by address") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("You can find the printer's IP address on its screen under Wi-Fi or network settings, for example 192.168.1.23.")
                OutlinedTextField(
                    text, { text = it }, label = { Text("Printer address") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Printer address" },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(text) }, enabled = text.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
    )
}


// ---------------------------------------------------------------- setup & settings

@Composable
private fun SetupCard(paper: PaperSize, onPaper: (PaperSize) -> Unit, imperial: Boolean, onImperial: (Boolean) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        CenteredIllustration { PrinterIllustration(size = 150.dp) }
        Text("Your setup", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text("You can change these any time in Settings.", style = CaptionStyle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        DefaultsEditor(paper, onPaper, imperial, onImperial)
    }
}

/** Paper + units pickers, shared by the setup card and Settings. */
@Composable
fun DefaultsEditor(paper: PaperSize, onPaper: (PaperSize) -> Unit, imperial: Boolean, onImperial: (Boolean) -> Unit) {
    Text("Paper in your printer", style = MaterialTheme.typography.titleMedium)
    PaperPicker(paper, onPaper)
    Text("Your ruler or tape measure", style = MaterialTheme.typography.titleMedium)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceCard("Metric", "Centimetres and millimetres", selected = !imperial, onSelect = { onImperial(false) }, icon = Icons.Rounded.Straighten)
        ChoiceCard("Imperial", "Inches, with fractions like 1/8 and 1/16", selected = imperial, onSelect = { onImperial(true) }, icon = Icons.Rounded.Straighten)
    }
}

@Composable
fun SettingsScreen(c: AppController, s: UiState) {
    StepScaffold(title = "Settings", onBack = { c.back() }) {
        DefaultsEditor(s.prefs.defaultPaper, c::setDefaultPaper, s.prefs.imperial, c::setImperial)
        Text("You can still pick a different paper for a single print on the printer screen.", style = CaptionStyle)
        androidx.compose.material3.HorizontalDivider()
        SettingSwitch("Use wallpaper colours (Material You)", "Instead of TrueSize's own colours.", s.prefs.useMaterialYou, c::setMaterialYou)
        SecondaryButton("Show the intro again", c::showOnboarding)
        SecondaryButton("Advanced (printer details, calibration)", c::openAdvanced)
    }
}

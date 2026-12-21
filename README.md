# SewTrue

**Print sewing patterns from your Android phone at exactly 100%.**

Phone print plugins (Mopria, Canon Print Service and others) usually "fit to page" and shrink every page by 3–6%. The
5 cm test square comes out at 4.8 cm, and the garment doesn't fit. SewTrue sends pages straight to your Wi-Fi printer at
the exact paper size with scaling turned off. A one-time test print and a ruler confirm the result, or correct it.

<p align="center">
  <img src="docs/screenshots/intro.png" width="200" alt="Intro screen: Patterns at their true size">
  <img src="docs/screenshots/sizes.png" width="200" alt="Choosing which sizes to print from a layered PDF">
  <img src="docs/screenshots/adjust.png" width="200" alt="Entering the measured size of the test square with a ruler dial">
  <img src="docs/screenshots/result.png" width="200" alt="Result: your printer was shrinking pages by 4%. We fixed that.">
</p>

The app is made for people who sew, not for people who know printers. It walks you through one flow, in plain words:

**Pick pattern → (choose sizes) → choose printer → print test page → "Does the square measure right?" → print all**

## Features

- **Exact size, direct to the printer.** Printers on your Wi-Fi are found automatically, or you can add one by IP address.
- **Test page and calibration.** Tap "It's correct ✓", or say what you measured on a ruler dial. No keyboard is needed,
  but you can type values such as `4.8`, `2 1/8` or `1 15/16`. SewTrue saves a correction for each printer and paper size,
  separately for width and height. A difference of more than 10% makes it ask "A4 or Letter?" instead of silently
  correcting.
- **Size layers.** In layered PDFs, tick only the sizes you need: less ink, and the lines are easier to follow.
- **Tiling.** Large copy-shop pages (A0 and similar) are split onto A4 or Letter with overlap, alignment marks, tape
  lines and row/column labels. Empty tiles are skipped, and an assembly map is printed first.
- **A4 and Letter.** A pattern made for the other paper size stays at 100%, centred, with a clear warning about what gets cut off.
- **Pictures too.** Print an image at a given width or at the DPI stored in the file.
- **Fallback.** If a printer can't be reached directly, SewTrue uses the phone's own print dialog and corrects for its shrinking.
- **Open with / Share to SewTrue** from any app, for PDFs and images.
- **English and Norwegian (bokmål)** everywhere, including the text printed on tiles, maps and the test sheet.
- Light and dark mode, large touch targets, screen-reader labels and dynamic type.
- **Private.** SewTrue talks only to printers on your local network. It has no accounts, ads, analytics or internet access.

## Download

Get the latest APK from [Releases](../../releases/latest), open it on your phone and allow "install unknown apps"
for your browser or file manager. Android 8.0 or newer is required. The phone must be on the same Wi-Fi as the printer.

SewTrue is not on Google Play (yet). The release APKs are debug-signed builds.

## Printer support

SewTrue's main path works with printers that support **AirPrint or IPP Everywhere**, which covers most Wi-Fi printers
sold in recent years. It sends Apple Raster (URF) or PWG Raster pages.

- **Tested:** a Canon inkjet over Wi-Fi, plus the fake printer in `tools/` (see below).
- **Should work but is untested:** other Canon PIXMA/MAXIFY models, and HP, Epson and Brother printers with AirPrint.
  Reports, good or bad, are very welcome in [Issues](../../issues). Please include the printer model and
  what the test square measured.
- **Other printers:** use the "phone's print dialog" option. SewTrue measures and corrects the shrinking there too.

## How it works

1. **Discovery.** NsdManager browses `_ipp._tcp` and `_ipps._tcp` and resolves each service. The TXT record gives
   `rp` (resource path, usually `ipp/print`), `ty` (model) and `UUID`. The printer URI becomes `ipp://host:631/ipp/print`.
   Add-by-IP tries `ipp/print`, `ipp/printer`, `ipp` and `printers/printer`.
2. **Get-Printer-Attributes.** SewTrue reads `document-format-supported`, `media-supported`, `media-ready`,
   `media-col-database` (sizes plus margins, which also tells us about borderless), `print-scaling-supported`,
   `printer-resolution-supported`, `pwg-raster-document-resolution-supported`, `pwg-raster-document-type-supported`,
   `urf-supported`, `printer-make-and-model`, `operations-supported` and the printer state.
3. **Choosing a format.** Apple Raster (URF) is used when available on Canon printers or when PWG is missing. Otherwise
   PWG Raster is used. The resolution is 300 dpi by default, or 600 dpi in Advanced. Colour is sRGB 24-bit, or 8-bit grey.
4. **Rendering.** Each sheet is a `SheetPlan`: placements of source-page regions plus vector marks. It is rendered
   by PDFium at the exact physical paper size (`round(mm / 25.4 × dpi)` pixels) in 256-row bands, converted, compressed
   with PackBits and written to a temporary file. The calibration correction scales everything around the sheet centre.
5. **Validate-Job, then Print-Job.** The job is sent with `print-scaling=none`, `media-col` (exact `media-size` in
   1/100 mm, and margins 0 for borderless or the printer's own margins otherwise) and `ipp-attribute-fidelity=false`.
   If the printer rejects attributes, the request is relaxed step by step: drop the margins, then use the `media`
   keyword instead of `media-col`, then drop print-scaling. The raster is always exact-size, so a printer has nothing to "fit".
6. **Job tracking.** Get-Job-Attributes is polled until the job completes, so "Printed" is reported only when the
   printer confirms it.
7. **Fallback.** Android PrintManager with a custom PrintDocumentAdapter. It plans the sheets for the paper chosen in
   the dialog, renders them at 200 dpi into a PDF whose pages are exactly that paper size, and pre-scales by the
   calibration stored for "Phone's print dialog" + that paper.

### Size layers

Layers are listed from `/OCProperties /OCGs`, with names and default visibility, in `/Order` order. To print chosen
sizes only, SewTrue appends an **incremental update** to a copy of the PDF. It adds a new revision of the object that
holds the default configuration `/D`, with `/BaseState /ON`, `/ON [chosen]`, `/OFF [others]`, and with `/AS`
(auto-state by usage) and `/RBGroups` removed. A new xref section (classic table or xref stream, matching the file)
points back with `/Prev`. The original bytes are untouched, fonts and images aren't rewritten, and because objects keep
their numbers, string encryption keys stay valid. PDFium then renders the copy.

## Building

Requirements: JDK 17–24 (21 recommended) and the Android SDK with platform 36. The Gradle wrapper does the rest.

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :shared:allTests            # unit + end-to-end tests (JVM)
./gradlew :shared:testDebugUnitTest   # the same common tests on the Android unit-test runtime
./gradlew :androidApp:assembleDebug   # → androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Gradle 8.14 does not run on JDK 25. If that is your default (Android Studio bundles it), point
`org.gradle.java.home` in `~/.gradle/gradle.properties` at a JDK 21.

### Testing without a printer

```bash
python3 tools/make_sample_pdfs.py samples      # layered A4, A0 copy-shop and Letter sample patterns
python3 tools/fake_ipp_printer.py --port 8631 --out jobs
```

`fake_ipp_printer.py` is an independent fake AirPrint/IPP Everywhere printer. It has its own IPP parser and
URF/PWG decoder, saves every page as a PNG, and prints the measured ink box in mm. In the Android emulator, add the
printer by address `10.0.2.2:8631`. Add `--rate 50` (KB/s) and/or `--stall 150` (seconds) to make it take in jobs like a
slow inkjet, to check that long jobs survive a locked screen or a printer that pauses mid-page.

### Tests

The common tests cover the IPP codec (against byte fixtures and round-trips), PWG/URF headers and PackBits,
calibration maths, fraction parsing, tiling and blank-tile detection, PDF layer rewriting (classic and compressed
files, repeated revisions, damaged xref) and page geometry. The JVM-only tests add an end-to-end print to a fake IPP
printer, where the 5 cm square must decode to 50 mm ± 0.1 mm, and a check that every user-visible text has a Norwegian
translation.

## Architecture

```
shared/                         Kotlin Multiplatform: everything except platform glue
  commonMain/app/sewtrue/
    ipp/        IPP/1.1 binary codec (RFC 8010), request builders, printer capabilities, Ktor client
    raster/     PackBits line compression, PWG Raster ("RaS2") and Apple Raster/URF ("UNIRAST") writers
    pdf/        minimal PDF object parser (xref tables and streams, object streams, Flate, repair),
                layer (OCG) listing and incremental-update rewriting of /OCProperties /D
    render/     SheetPlan → exact-size pixels in bands (calibration, rotation, marks, block font, blank detection)
    layout/     PrintPlanner (fit / rotate / crop / tile), TilePlanner, calibration sheet, assembly map
    calibration/ X/Y correction maths and plain-language outcome
    units/      cm/mm/inch parsing with fractions
    i18n/       tr("English text", args) with {0} placeholders + Norwegian dictionary; a test fails on any missing key
    print/      DirectPrinter (IPP raster path), platform service interfaces, profiles and preferences
    app/        AppController: the guided flow as a state machine (StateFlow<UiState>)
    ui/         Compose Multiplatform UI (Material 3): theme, illustrations, screens
  androidMain/  PDFium renderer (io.legere:pdfiumandroid), image source, NsdManager discovery,
                PrintManager fallback (PrintDocumentAdapter), OkHttp engine, actuals
  jvmMain/      actuals so all common tests run on the JVM
  iosMain/      actuals for the iOS roadmap (only compiled with -Psewtrue.enableIos=true on a Mac)
  commonTest/, jvmTest/   unit tests and the fake-printer end-to-end test
androidApp/     Activity, ViewModel host, manifest (share/open intents), adaptive icon
tools/          sample PDF generator, independent fake IPP printer
docs/DECISIONS.md
```

## Known limitations

- Canon borderless printing may enlarge slightly ("extension amount"). The test print shows it and the calibration fixes
  it, or you can turn borderless off in Advanced.
- With a correction above 100%, content near the very edge of a sheet can move into the unprintable margin.
- Encrypted PDFs whose layer config is inside an object stream cannot have layers changed. They print with all layers.
- Password-protected PDFs aren't supported.
- Pages are always printed portrait. Landscape pages are turned a quarter, never scaled.
- The fallback path renders at 200 dpi.
- Certificates are not checked on `ipps` connections to local printers, because printers use self-signed certificates.
  This client is used only for local printers.

## iOS roadmap

The shared module is ready for iOS: all logic and UI live in `commonMain`, and `iosMain` already has actuals for zlib,
dates, colours and images. Still to do:

1. Enable the targets on a Mac with `-Psewtrue.enableIos=true` and add an Xcode app that hosts
   `ComposeUIViewController { SewTrueApp(...) }`.
2. Discovery: `NSNetServiceBrowser`/`Network.framework` browsing `_ipp._tcp` with TXT records (needs
   `NSLocalNetworkUsageDescription` and `NSBonjourServices`).
3. PDF rendering: PDFium for iOS (bblanchon/pdfium-binaries xcframework + cinterop) to keep the same layer behaviour,
   or PDFKit, which honours `/D` too.
4. Fallback: `UIPrintInteractionController` with exact-size pages and the same calibration.
5. Settings via `NSUserDefaultsSettings` and Ktor's Darwin engine (already in the version catalog).

## Contributing

Issues and pull requests are welcome. Before sending code, please run `./gradlew :shared:allTests :androidApp:assembleDebug`.

- **Printer reports** are the most useful contribution right now: the model, whether direct printing worked, and what
  the test square measured.
- **Translations:** user-visible text is written in English as `tr("…")` in the code, with `{0}` placeholders. Each
  language is a dictionary in `shared/src/commonMain/kotlin/app/sewtrue/i18n/` (see `Norwegian.kt`). A test fails if any
  text is missing a translation.
- Design decisions and their reasons are recorded in [docs/DECISIONS.md](docs/DECISIONS.md).

## License

SewTrue is released under the [MIT License](LICENSE).

It uses [PDFium](https://pdfium.googlesource.com/pdfium/) (BSD-3-Clause) through
[pdfiumandroid](https://github.com/johngray1965/PdfiumAndroidKt) (Apache-2.0), plus Kotlin, Ktor, Compose Multiplatform,
kotlinx and AndroidX libraries (Apache-2.0) and multiplatform-settings (Apache-2.0). MuPDF was deliberately avoided
because of its AGPL licence.

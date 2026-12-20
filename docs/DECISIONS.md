# Decisions

Decisions made for SewTrue v1, why they were made, and what follows from each.

## Platform and stack

| Decision | Reason |
|---|---|
| Android first, iOS later, with **Kotlin Multiplatform** (`shared` + `androidApp`) | Most logic (IPP, raster, PDF, layout, calibration) is pure Kotlin and should be written once. |
| UI with **Compose Multiplatform** (Material 3) in `shared/commonMain` | One UI for both platforms. Platform services sit behind interfaces (`PlatformServices`). |
| Brand palette by default (cream, terracotta, soft teal); Material You only as an Advanced option | A warm, crafty identity. Wallpaper colours made the app look generic. |
| Illustrations drawn with Canvas/vector code, adaptive vector launcher icon | Crisp at every size, follow light and dark theme, no bitmaps. |
| Kotlin 2.2.21, AGP 8.13.2, Gradle 8.14.3, compileSdk/targetSdk 36, minSdk 26 | A known-compatible stable set. `pdfiumandroid` 1.0.35 is built with Kotlin 2.2 metadata, while 2.x needs Kotlin 2.3+/2.4. |
| Extra `jvm()` target in `shared` | `:shared:allTests` runs every common test quickly and hosts the fake-printer end-to-end test. |
| iOS targets behind `-Psewtrue.enableIos=true` | Kotlin/Native iOS targets can't be built on Linux. `iosMain` actuals exist for the roadmap. |
| Storage: `multiplatform-settings` (SharedPreferences on Android) with JSON profiles | Small data and multiplatform. SQLDelight would be overkill. |

## Printing

| Decision | Reason |
|---|---|
| **Main path: our own IPP client** (binary IPP/1.1 encoding over HTTP POST with Ktor) | Plugins "fit to page". Only talking to the printer directly lets us send `print-scaling=none` and an exact-size raster. JIPP was not used because it is JVM-only. |
| Operations: Get-Printer-Attributes, Validate-Job (if supported), Print-Job, Get-Job-Attributes | Validate-Job lets us discover unsupported attributes before sending a large document. Get-Job lets us say "printed" honestly. |
| **We rasterise** at the printer's resolution to the **exact physical paper size** | A raster page the size of the media leaves nothing to scale. |
| Both **PWG Raster** and **URF** encoders in shared Kotlin, with PackBits-style compression | PWG is mandatory for IPP Everywhere. URF is what AirPrint printers (including many Canon inkjets) accept. In auto mode Canon gets URF and others get PWG. |
| Resolution 300 dpi by default, 600 dpi optional | Plenty for pattern lines. Halves memory and transfer time. |
| `print-scaling=none`, `media-col` with exact `media-size`, borderless margins when the printer lists them | Exact size. Borderless avoids cropping the pattern margins. |
| `ipp-attribute-fidelity=false`, with a relaxation sequence if attributes are rejected | Better to print exact-size raster with fewer attributes than to fail. |
| Sending the PDF directly is not used in v1 | Layer choice, tiling, marks and calibration all happen in our renderer. A PDF would bypass them. Raster is the default per the brief. |
| Discovery with **NsdManager** (`_ipp._tcp`, `_ipps._tcp`), read `rp`/`ty`/`UUID`; add-by-IP fallback | Built in, no permissions needed. Plain `ipp` is preferred over `ipps` when both exist. |
| **Fallback: Android PrintManager** + custom PrintDocumentAdapter at exact page size + calibration | Works with any printer plugin. Calibration makes up for the plugin's shrink. |
| Calibration correction is applied in both paths | Even the direct path can be off (for example Canon borderless expansion). One measurement fixes it either way. |
| Profile per **printer + paper**, holding scale X/Y, backend, borderless flag and last verified date | Shrink depends on printer, paper and path. A profile from another backend or borderless setting is not reused. |

## PDF

| Decision | Reason |
|---|---|
| **PDFium** through `io.legere:pdfiumandroid` | BSD licence, maintained, on Maven Central. **MuPDF was rejected (AGPL).** |
| Layers (OCGs): rewrite the default config `/D` (`/ON`, `/OFF`, `/BaseState /ON`, remove `/AS`, `/RBGroups`) in a **temporary copy** | PDFium has no public API to toggle OCGs, but it honours `/D` when rendering for view. |
| The copy is an **incremental update** that replaces only the object containing `/D`, under its own object number | The original bytes stay untouched, and fonts and images don't need rewriting. It works with xref streams and object streams, and keeps encrypted strings valid. |
| Our own minimal PDF parser in common Kotlin, with repair by scanning when the xref is broken | Needed on both platforms. Only the catalog, OC properties and xref are touched. |
| Page sizes from PDFium at 7200 "dpi" (1/100 pt), honouring `/Rotate` | The library's integer point sizes are too coarse for exact printing. |

## Measuring and UX

| Decision | Reason |
|---|---|
| Measuring is **manual** (no camera in v1) | Reliable, simple and private. |
| Test page = the pattern page with the test square (page 1 by default), or our own sheet with a 15 cm / 6 in line in each direction plus a square | Patterns already contain a square. Long lines make a 0.5% error visible. |
| Big "It's correct ✓" button; "No, it's a bit off" opens a **separate adjustment page** | Text fields on the measure page sat under the on-screen keyboard. |
| Adjustment by a draggable ruler wheel (½ mm / 1/16 in snaps), ±1/±5 mm or ±1/16/±1/4 in buttons; typing only in a dialog | No keyboard is needed, and when typing, the dialog always sits above the keyboard. The ruler starts at the expected size and shows it as a dashed line. Height defaults to the width. |
| Default paper and units are chosen on the last intro card and can be changed in Settings; the printer screen can still override the paper for one print | Users asked for a saved default. The units also decide the calibration sheet (15 cm or 6 in). |
| More than 10% off → ask "A4 or Letter?" instead of correcting | A wrong paper size or a typo is likelier than a 10% printer shrink. |
| Under 0.3% off counts as correct | Below what a ruler can measure. |
| Plain-language result: "Your printer was shrinking pages by 4%. We fixed that." | Non-technical audience. Words like IPP, raster or OCG never appear in the main UI. |
| Tiling with 10 mm overlap, 10 mm minimum label margin, dashed tape lines, alignment crosses, row/column labels, assembly map; **blank tiles skipped** (checked at 40 dpi, any pixel darker than 248/255 counts as ink) | Saves paper and keeps faint lines safe. Margins keep labels inside the printable area. |
| Margin labels on tiles are not scaled by the calibration correction | A scale-up would otherwise push them off the paper. Marks that line up with content are still corrected. |
| A4/Letter mismatch: stay at 100%, centre, warn with the cropped amount | Never scale a pattern silently. |
| Pages are printed portrait. Landscape pages are rotated 90°, never scaled | Raster media is portrait. Rotation keeps 100%. |

## Languages

| Decision | Reason |
|---|---|
| Our own `tr("English text", args)` with `{0}` placeholders and a Norwegian map in shared Kotlin, instead of Android `strings.xml` or Compose resources | It works in the controller, in printed marks and on iOS without resource plumbing. The English source stays readable in the code. |
| A JVM test scans the sources: every `tr()` key needs a Norwegian entry with matching placeholders, and unused entries fail too | "Everything translated" stays true as the app changes. |
| Language: phone language by default, overridable in Settings; `localeConfig` lists en and nb for Android's per-app language | Norwegian users with English phones (and the reverse) can choose. |
| Norwegian numbers use a decimal comma and a non-breaking space before % | Norwegian typography. |
| The block font gained Æ, Ø and Å | Tile labels and the map are printed in the chosen language. |

## Long print jobs (1.3.1)

A printer takes in a job only as fast as it prints, and can pause for minutes (drying, paper feed, an empty tray). If the
connection drops in the meantime, the printer abandons the job halfway. So:

- Print-Job uploads have no total time limit and give up only after 30 minutes without the printer taking any data.
  Other requests keep short timeouts, so an unreachable printer is still reported quickly.
- While a job is being prepared and sent, a small foreground service ("Printing your pattern…" notification) holds a
  wake lock and a Wi-Fi lock, so locking the screen or switching apps doesn't freeze the app. The screen also stays on
  while the app is busy.
- A connection lost mid-job gets its own message instead of "couldn't reach the printer".

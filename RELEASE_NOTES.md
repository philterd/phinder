# Release Notes

Notable changes to Phinder, most recent first.

## 1.0.0 - Unreleased

### Added

- **Risk scoring for discovered PII.** Phinder now scores every file, and the scan as a whole, by how sensitive the PII in it is rather than only by how much of it there is: `Risk Score = Sum(severity * count * confidenceFactor)`, reported alongside a risk level from `NONE` to `CRITICAL`. Each entity type has a built-in severity (a Social Security number outranks a city name out of the box), overridable per type with `--severities <file>`. The per-file sections of both reports are ordered by Risk Score by default, with `--sort-by risk|magnitude|density|name` to reorder, `--min-risk` to omit low-risk files from the listing, and `--top` to size the candidates table. Risk figures and the severities in effect are written to `report.json`, `report.html`, and the MongoDB report history. The Magnitude and Density Scores are unchanged: weights still default to 1.0 and tune those scores only, so existing reports keep their existing numbers. The Risk Score is a prioritization aid, not a compliance determination or a measure of regulatory exposure.
- **Starter redaction policy generation.** A new `--emit-policy <file>` option turns a scan into a starter [Philter](https://www.philterd.ai/philter/) / [Phileas](https://www.philterd.ai/phileas/) redaction policy: it enables each detected entity type with a `REDACT` strategy, so discovery and redaction become one workflow. It writes JSON by default, or [PhiSQL](https://github.com/philterd/phisql) when the output file ends in `.phisql` (validated against the PhiSQL compiler before it is written). The output loads unchanged into Philter or Phileas. Types that need a supplied custom policy to detect (custom identifiers, sections, or PhEye name detection) are reported as skipped rather than guessed at. The generated policy is a starting point to review, tune, and measure (for example with Philter Scope), not a guarantee; redaction is probabilistic and you are responsible for validating the policy against your own data.

### Fixed

- **`.xlsx` and `.ppt` files now scan in the packaged jar.** The shaded jar dropped some of Apache POI's service registrations, so these files failed with a text extraction error and any PII in them went unreported.
- **A missing or incompatible native library no longer stops the scan.** If OCR's native libraries could not be loaded, Phinder exited without writing a report. The affected file now fails with an error on stderr, the scan continues, and the exit code is 1.
- **Reports now list files that could not be scanned.** Previously these appeared only on stderr and in the exit code, so a report could read as clean with files missing from it. The HTML report shows them first with the reason, the JSON report adds `filesFailed` and `failedFiles`, and the MongoDB report history adds `failed_files`. This covers processing errors, unsupported file types, and missing inputs. Reasons give exception types rather than messages, since a parser's message can quote document text; the full message goes to stderr only.
- **`--skip-unchanged` retries files that failed.** A hash was recorded before a file was processed, so a failed file was skipped on the next run. Hashes are now recorded only after a successful scan. Hashes already in a scan log are not re-evaluated: run `--clean` once to retry files that failed under an earlier build.
- **An unreadable subdirectory no longer stops the scan.** The subdirectory is reported as failed, a report is still written, and every other file in the walk is still scanned.
- **Scanned pages in mixed PDFs are now read.** OCR ran only when a whole PDF had almost no text, so one text page, such as a typed cover page, left every scanned page unread and the file looked clean. Phinder now decides page by page: a page with little text that contains an image goes to OCR. If OCR is unavailable for such a page, the file is reported as not scanned.
- **OCR now works in the Docker image.** The runtime image moved to Ubuntu 26.04 for the Leptonica version Tess4J needs, and sets `TESSDATA_PREFIX`. CI now builds the image and runs OCR in it on every push and pull request.
- **Files Skipped is now accurate.** With `--skip-unchanged`, every file processed successfully was also counted as skipped. The count now covers only files that were actually skipped.
- **The HTML report escapes file names and entity type names.** A file name containing HTML, which a scanned directory can supply, was written into `report.html` unescaped and would run in the browser of anyone opening the report.

### Changed

- **Now built on Phileas 4.5.0 and Java 25** (previously Phileas 3.3.0 and Java 21), and depends on PhiSQL 1.6.0 for the PhiSQL policy output.
- **`physician-name` and `medical-condition` are no longer detected.** Phileas 4.5.0 removed both filters (the medical-condition filter never detected anything). To find them, supply a `--policy` with a PhEye filter backed by a suitable model.
- **EIN detection.** Phinder now detects U.S. Employer Identification Numbers (`ein`, format `NN-NNNNNNN`). In Phileas 4.5.0 the SSN filter no longer reports values in that format, so without this they would go unreported. `ein` has a default severity of 5.0, and `--emit-policy` maps it to the PhiSQL `EIN` entity.
- **Dependencies updated.** Apache POI 6.0.0, Apache Tika 4.2.0, the MongoDB driver 5.14.0, simple-java-mail 9.3.9, and JUnit Jupiter 6.1.3 are major-version upgrades; Tess4J 5.20.0, commons-csv 1.14.1, commons-io 2.22.0, PDFBox 3.0.8, picocli 4.7.7, Log4j 2.26.1, lz4-java 1.12.1, and mongo-java-server 1.47.0 (test) are minor or patch upgrades. Build plugins moved to maven-compiler 3.16.0, maven-shade 3.6.2, and central-publishing 0.12.0.

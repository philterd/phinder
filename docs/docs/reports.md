# Reports

Phinder always generates an HTML and JSON report (`report.html` and `report.json`).

## Report Formats

| Format | File | Description |
|--------|--------|-------------|
| **HTML** | `report.html` | A modern, visually attractive HTML report. |
| **JSON** | `report.json` | A machine-readable JSON file. |

## Generating a Report

Reports are always generated at the end of a scan. 

### Example

```bash
java -jar phinder.jar -i input.txt
```

## Report Content

Every report includes:
1. **Report ID**: A unique UUID for the scan.
2. **Timestamp**: The date and time the scan was completed.
3. **Aggregate Risk Score and Risk Level**: How sensitive the PII across all files is. See [Risk Scoring](configuration/risk-scoring.md).
4. **Aggregate Magnitude Score**: Total magnitude across all files.
5. **Aggregate Density Score**: Magnitude score divided by total word count across all files.
6. **Aggregate PII Counts**: Total number of occurrences for each PII type.
7. **Files Skipped**: The number of files skipped because they hadn't changed since the last scan.
8. **Files Failed**: Each path that could not be scanned and why, such as an unsupported file type, an unreadable file, or an OCR failure. See [Files That Could Not Be Scanned](#files-that-could-not-be-scanned).
9. **PII Weights and Severities**: The weights used for the Magnitude Score, and the severity used for each detected PII type in the Risk Score.
10. **Best Candidates for Redaction Testing**: A table of the highest-scoring files, capped by `--top` (HTML format only).
11. **Per-file Details**: For each file, the Risk Score and Risk Level, the Magnitude and Density Scores, and the counts of each PII type found.

## Files That Could Not Be Scanned

A file that fails is not included in any score or count, so it may contain PII that the report does not show. The HTML report lists these files at the top, and the JSON report records them in `filesFailed` (the count) and `failedFiles` (each path and reason). `--min-risk` does not hide them. A reason gives the failure and its exception types, not the exception message, because a parser's message can quote the document it was reading. The full message is printed to stderr only. An unreadable subdirectory is listed as a single entry, and the rest of the directory tree is still scanned. Phinder exits with code 1 when anything could not be scanned.

## Ordering and Filtering

The per-file sections are ordered by Risk Score by default, so the files worth remediating first appear first. Use `--sort-by risk|magnitude|density|name` to change the ordering, `--min-risk` to leave low-risk files out, and `--top` to size the candidates table:

```bash
java -jar phinder.jar -i my_docs/ -R --sort-by risk --min-risk 50 --top 10
```

`--min-risk` changes which files are listed, not which files were scanned. Aggregate scores and counts always cover the whole scan, and the JSON report records both `filesReported` and `filesScanned`.

## Report History

Any run given a MongoDB URI, with `--mongodb` or the `PHINDER_MONGODB_URI` environment variable, saves its report to the `reports` collection of the `phinder` database, with a timestamp. This happens whether or not the scan log (`--log` or `--skip-unchanged`) is enabled.

```bash
java -jar target/phinder-1.0.0-SNAPSHOT.jar -i src/test/resources/input.txt --mongodb "mongodb://localhost:27017"
```

`--clean` leaves the report history in place. `--clean-reports` deletes it. See [Scan Logging and Skipping](usage.md#scan-logging-and-skipping).

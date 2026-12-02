# Usage Guide

## Processing Files

You can specify one or more files using the `-i` or `--input` option:

```bash
java -jar phinder.jar -i file1.txt -i file2.pdf
```

## Processing Directories

To process all supported files in a directory:

```bash
java -jar phinder.jar -i /path/to/directory
```

### Recursive Search

Use the `-R` or `--recursive` flag to traverse subdirectories:

```bash
java -jar phinder.jar -i /path/to/directory -R
```

## CSV Customization

When processing CSV files, you can specify the delimiter and quote character:

```bash
java -jar phinder.jar -i data.csv --csv-delimiter=";" --csv-quote="'"
```

## Generating a Starter Redaction Policy

Phinder can turn a scan into a starter [Philter](https://www.philterd.ai/philter/) / [Phileas](https://www.philterd.ai/phileas/) redaction policy, so discovery and redaction become one workflow. Add `--emit-policy` with an output file:

```bash
java -jar phinder.jar -i my_docs/ -R --emit-policy starter-policy.json
```

The flow is scan, then policy, then apply:

1. **Scan.** Phinder finds the entity types present across the inputs.
2. **Policy.** It writes redaction-policy JSON that enables each detected type with a `REDACT` strategy. The output loads unchanged into Philter or Phileas. Use a `.phisql` file extension to get the policy as [PhiSQL](https://github.com/philterd/phisql) instead, which compiles to the same JSON. Types that need a supplied custom policy to detect (custom identifiers, sections, or PhEye name detection) are reported as skipped rather than guessed at.
3. **Apply.** Use the policy with Philter or Phileas directly, or tune it first (change strategies, add conditions, ignore terms) and re-run.

This is a starting point to review, tune, and measure (for example with [Philter Scope](https://www.philterd.ai/philter-scope/)) before you rely on it. Redaction is probabilistic: it reduces how much sensitive data gets through, it does not catch every instance, and you are responsible for validating the policy against your own data.

## Large File Support

Phinder is designed to handle very large files efficiently. Specifically, `.log` files are processed line-by-line to minimize heap usage.

## Scan Logging and Skipping

To speed up subsequent scans, Phinder can maintain a log of scanned files and their xxHash64 hashes using a MongoDB database.

### MongoDB Configuration

Give the MongoDB connection string with `--mongodb`, or set it in the `PHINDER_MONGODB_URI` environment variable. `--mongodb` takes precedence when both are set. Phinder stores its data in a database named `phinder`.

```bash
export PHINDER_MONGODB_URI="mongodb://localhost:27017"
```

The examples below assume the variable is set. Setting it keeps credentials in the connection string out of the command line.

Any run with a MongoDB URI, from either source, also saves its report to the report history, whether or not the scan log is enabled. See [Report History](reports.md#report-history).

### Generating a Scan Log

`--log` records each scanned file's path and hash:

```bash
java -jar phinder.jar -i /path/to/data --log
```

### Skipping Unchanged Files

On the next run, use `--skip-unchanged` to skip any file that hasn't changed (based on its xxHash64 hash):

```bash
java -jar phinder.jar -i /path/to/data --skip-unchanged
```

Phinder will compare the file names and hash values in the MongoDB database to determine if a file can be skipped. The count of skipped files will be included in the reports. A hash is recorded only after a file is scanned successfully, so a file that failed is retried on the next run. `--skip-unchanged` also records hashes, so it can be used without `--log`.

### Cleaning the Scan Log

To clear the recorded hashes and paths, use the `--clean` option:

```bash
java -jar phinder.jar --clean
```

All files are scanned again on the next run with `--skip-unchanged`. `--clean` does not delete the report history.

With `-i`, Phinder clears the scan log first and then scans the input, recording new hashes:

```bash
java -jar phinder.jar -i /path/to/data --clean
```

### Deleting the Report History

To delete every report saved to MongoDB, use `--clean-reports`. The scan log is not changed. Combine it with `--clean` to clear both:

```bash
java -jar phinder.jar --clean-reports
```

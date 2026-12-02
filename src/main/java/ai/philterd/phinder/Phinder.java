/*
 * Copyright 2026 Philterd, LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package ai.philterd.phinder;

import ai.philterd.phileas.PhileasConfiguration;
import ai.philterd.phileas.model.filtering.Span;
import ai.philterd.phileas.model.filtering.TextFilterResult;
import ai.philterd.phileas.policy.Identifiers;
import ai.philterd.phileas.policy.Policy;
import ai.philterd.phileas.policy.filters.*;
import ai.philterd.phileas.policy.filters.Currency;
import ai.philterd.phileas.policy.filters.Date;
import ai.philterd.phileas.services.context.DefaultContextService;
import ai.philterd.phileas.services.disambiguation.vector.InMemoryVectorService;
import ai.philterd.phileas.services.filters.filtering.PlainTextFilterService;
import ai.philterd.phileas.services.strategies.rules.*;
import ai.philterd.phileas.services.strategies.dynamic.*;
import ai.philterd.phileas.services.strategies.ai.*;
import ai.philterd.phinder.processors.CsvProcessor;
import ai.philterd.phinder.processors.DocumentProcessor;
import ai.philterd.phinder.processors.EmailProcessor;
import ai.philterd.phinder.processors.ExcelProcessor;
import ai.philterd.phinder.processors.ImageProcessor;
import ai.philterd.phinder.processors.LogProcessor;
import ai.philterd.phinder.processors.PdfProcessor;
import ai.philterd.phinder.processors.PlainTextProcessor;
import ai.philterd.phinder.processors.PowerPointProcessor;
import ai.philterd.phinder.processors.RtfProcessor;
import ai.philterd.phinder.processors.WordProcessor;
import com.google.gson.Gson;
import net.jpountz.xxhash.StreamingXXHash64;
import net.jpountz.xxhash.XXHashFactory;
import org.apache.commons.io.FileUtils;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.tika.Tika;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

@Command(name = "phinder", mixinStandardHelpOptions = true, version = "phinder 1.0.0",
        description = "Identifies PII in text using Phileas.")
public class Phinder implements Callable<Integer> {

    @Option(names = {"-i", "--input"}, description = "The input file(s) or directories (text, Markdown, PDF, Word, Excel, PowerPoint, CSV, RTF, PNG, JPG/JPEG, EML, MSG, or LOG). Required unless only cleaning the scan log or report history.")
    private List<File> inputFiles;

    @Option(names = {"-R", "--recursive"}, description = "Recursively traverse directories.")
    private boolean recursive;

    @Option(names = {"-p", "--policy"}, description = "The Phileas policy (JSON file).")
    private File policyFile;

    @Option(names = {"--csv-delimiter"}, description = "The CSV delimiter character (default: ,).", defaultValue = ",")
    private char csvDelimiter;

    @Option(names = {"--csv-quote"}, description = "The CSV quote character (default: \").", defaultValue = "\"")
    private char csvQuote;

    @Option(names = {"-w", "--weights"}, description = "The PII weights (JSON file) used for the magnitude score.")
    private File weightsFile;

    @Option(names = {"--severities"}, description = "PII risk severities (JSON file) overriding the built-in severity of each entity type in the risk score.")
    private File severitiesFile;

    @Option(names = {"--sort-by"}, description = "Order the per-file report sections by: ${COMPLETION-CANDIDATES}.", defaultValue = "RISK")
    private ReportOptions.SortBy sortBy;

    @Option(names = {"--min-risk"}, description = "Omit files scoring below this risk score from the per-file report sections. Aggregate totals still cover the whole scan.", defaultValue = "0")
    private double minRisk;

    @Option(names = {"--top"}, description = "How many files to list as candidates for redaction testing (default: 20).", defaultValue = "20")
    private int top;

    @Option(names = {"-l", "--log"}, description = "Enable the scan log using a MongoDB database.")
    private boolean log;

    @Option(names = {"-s", "--skip-unchanged"}, description = "Skip scanning files that haven't changed since the last scan log.")
    private boolean skipUnchanged;

    @Option(names = {"--clean"}, description = "Delete the scan log's recorded paths and hashes. The report history is kept.")
    private boolean clean;

    @Option(names = {"--clean-reports"}, description = "Delete the report history stored in MongoDB.")
    private boolean cleanReports;

    @Option(names = {"--mongodb"}, description = "The MongoDB URI for the scan log and report history. Defaults to the PHINDER_MONGODB_URI environment variable.")
    private String mongoDbUri;

    @Option(names = {"--emit-policy"}, description = "Write a starter redaction policy to this file, enabling the entity types found in the scan. Emits PhiSQL when the file ends in .phisql, otherwise JSON. A starting point to tune, not a guarantee.")
    private File emitPolicyFile;

    @Spec
    private CommandSpec spec;

    private PlainTextFilterService filterService;

    public static void main(final String[] args) {
        final int exitCode = new CommandLine(new Phinder())
                .setCaseInsensitiveEnumValuesAllowed(true)
                .execute(args);
        System.exit(exitCode);
    }

    static final String MONGODB_URI_ENV = "PHINDER_MONGODB_URI";

    // Package-private so tests can supply the environment.
    String environmentMongoDbUri() {
        return System.getenv(MONGODB_URI_ENV);
    }

    @Override
    public Integer call() throws Exception {

        if (mongoDbUri == null || mongoDbUri.isEmpty()) {
            mongoDbUri = environmentMongoDbUri();
        }

        final boolean noInput = inputFiles == null || inputFiles.isEmpty();

        if (noInput && !clean && !cleanReports) {
            throw new CommandLine.ParameterException(spec.commandLine(), "Missing required option: '--input=<inputFiles>'");
        }

        if (log || skipUnchanged || clean || cleanReports) {
            if (mongoDbUri == null || mongoDbUri.isEmpty()) {
                System.err.println("MongoDB URI is required when using --log, --skip-unchanged, --clean, or --clean-reports. Use --mongodb or set " + MONGODB_URI_ENV + ".");
                return 1;
            }
        }

        // With no input there is nothing to scan, so clean and stop. With input, cleaning waits until
        // the policy, weights, and severities have loaded, so a run that fails on them leaves the database untouched.
        if (noInput) {
            cleanDatabase();
            return 0;
        }

        final Policy policy;

        if (policyFile != null) {

            if (!policyFile.exists()) {
                System.err.println("Policy file does not exist: " + policyFile.getAbsolutePath());
                return 1;
            }

        final String policyJson = FileUtils.readFileToString(policyFile, StandardCharsets.UTF_8);
        final Gson gson = new Gson();
        policy = gson.fromJson(policyJson, Policy.class);
        System.out.println("Using policy from file: " + policyFile.getAbsolutePath());

        } else {
            policy = createDefaultPolicy();
            System.out.println("No policy file specified. Using default policy.");
        }

        final Properties properties = new Properties();
        final PhileasConfiguration phileasConfiguration = new PhileasConfiguration(properties);
        this.filterService = new PlainTextFilterService(
                phileasConfiguration,
                new DefaultContextService(),
                new InMemoryVectorService(),
                HttpClients.createDefault()
        );

        final List<DocumentProcessor> processors = List.of(
                new LogProcessor(),
                new PlainTextProcessor(),
                new PdfProcessor(),
                new WordProcessor(),
                new ExcelProcessor(),
                new PowerPointProcessor(),
                new CsvProcessor(csvDelimiter, csvQuote),
                new RtfProcessor(),
                new ImageProcessor(),
                new EmailProcessor()
        );

        int exitCode = 0;
        final PhinderReport report = new PhinderReport();

        ScanLog scanLog = null;

        if (log || skipUnchanged || clean) {
            scanLog = new ScanLog(mongoDbUri);
        }

        try {

            if (weightsFile != null) {

                if (!weightsFile.exists()) {
                    System.err.println("Weights file does not exist: " + weightsFile.getAbsolutePath());
                    return 1;
                }

                final String weightsJson = FileUtils.readFileToString(weightsFile, StandardCharsets.UTF_8);
                final Gson gson = new Gson();
                final Map<String, Object> weightsMap = gson.fromJson(weightsJson, Map.class);

                if (weightsMap != null) {
                    for (final Map.Entry<String, Object> entry : weightsMap.entrySet()) {
                        final String key = String.valueOf(entry.getKey());
                        final Double value = Double.valueOf(String.valueOf(entry.getValue()));
                        report.setWeight(key, value);
                    }
                }
            }

            if (severitiesFile != null) {

                if (!severitiesFile.exists()) {
                    System.err.println("Severities file does not exist: " + severitiesFile.getAbsolutePath());
                    return 1;
                }

                final String severitiesJson = FileUtils.readFileToString(severitiesFile, StandardCharsets.UTF_8);
                final Gson gson = new Gson();
                final Map<String, Object> severitiesMap = gson.fromJson(severitiesJson, Map.class);

                if (severitiesMap != null) {
                    for (final Map.Entry<String, Object> entry : severitiesMap.entrySet()) {
                        final String key = String.valueOf(entry.getKey());
                        final Double value = Double.valueOf(String.valueOf(entry.getValue()));
                        report.setSeverity(key, value);
                    }
                }
            }

            if (clean || cleanReports) {
                cleanDatabase();
            }

            for (final File inputFile : inputFiles) {
                if (!inputFile.exists()) {
                    System.err.println("Input file/directory does not exist: " + inputFile.getAbsolutePath());
                    report.addFailedFile(inputFile.getAbsolutePath(), "Input file or directory does not exist.");
                    exitCode = 1;
                    continue;
                }

                if (scanLog != null) {
                    scanLog.addScannedPath(inputFile.getAbsolutePath());
                }

                if (inputFile.isDirectory()) {
                    try {
                        if (scanDirectory(inputFile.toPath(), processors, policy, report, scanLog)) {
                            exitCode = 1;
                        }
                    } catch (final IOException e) {
                        System.err.println("Failed to walk directory: " + inputFile.getAbsolutePath() + " - " + e.getMessage());
                        report.addFailedFile(inputFile.getAbsolutePath(), failureReason("Directory walk stopped early", e));
                        exitCode = 1;
                    }
                } else {
                    if (processFileWithCheck(inputFile, processors, policy, report, scanLog)) {
                        exitCode = 1;
                    }
                }
            }

            generateReport(report);

            if (emitPolicyFile != null) {
                emitStarterPolicy(report);
            }

            return exitCode;

        } finally {
            if (scanLog != null) {
                scanLog.close();
                System.out.println("Scan log updated.");
            }
        }

    }

    private void cleanDatabase() {
        try (ScanLog cleaner = new ScanLog(mongoDbUri)) {
            if (clean) {
                cleaner.clean();
                System.out.println("Scan log cleaned.");
            }
            if (cleanReports) {
                cleaner.cleanReports();
                System.out.println("Report history cleaned.");
            }
        }
    }

    // Visits files one at a time, so millions of files do not have to fit in memory. Returns true if
    // anything failed. A path that cannot be read is recorded and the walk moves on to the next one.
    private boolean scanDirectory(final Path directory, final List<DocumentProcessor> processors, final Policy policy, final PhinderReport report, final ScanLog scanLog) throws IOException {

        final AtomicBoolean failed = new AtomicBoolean(false);

        Files.walkFileTree(directory, EnumSet.noneOf(FileVisitOption.class), recursive ? Integer.MAX_VALUE : 1, new SimpleFileVisitor<>() {

            @Override
            public FileVisitResult visitFile(final Path path, final BasicFileAttributes attributes) {
                if (Files.isRegularFile(path) && processFileWithCheck(path.toFile(), processors, policy, report, scanLog)) {
                    failed.set(true);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(final Path path, final IOException e) {
                recordUnreadablePath(path, e);
                return FileVisitResult.CONTINUE;
            }

            // Reached with an exception when listing a directory fails partway through.
            @Override
            public FileVisitResult postVisitDirectory(final Path path, final IOException e) {
                if (e != null) {
                    recordUnreadablePath(path, e);
                }
                return FileVisitResult.CONTINUE;
            }

            private void recordUnreadablePath(final Path path, final IOException e) {
                System.err.println("Could not read " + path.toAbsolutePath() + ": " + e);
                report.addFailedFile(path.toAbsolutePath().toString(), failureReason("Could not read", e));
                failed.set(true);
            }

        });

        return failed.get();

    }

    boolean processFileWithCheck(final File inputFile, final List<DocumentProcessor> processors, final Policy policy, final PhinderReport report, final ScanLog scanLog) {

        final String hash = getFileHash(inputFile);

        if (skipUnchanged && scanLog != null) {
            final String previousHash = scanLog.getFileHash(inputFile.getAbsolutePath());
            if (hash.equals(previousHash)) {
                System.out.println("Skipping unchanged file: " + inputFile.getName());
                report.incrementSkippedFiles();
                return false;
            }
        }

        final boolean failed = processFile(inputFile, processors, policy, report);

        // Recorded only on success, so that --skip-unchanged retries a file that failed.
        if (!failed && scanLog != null) {
            scanLog.putFileHash(inputFile.getAbsolutePath(), hash);
        }

        return failed;

    }

    private String getFileHash(final File file) {

        try {

            final XXHashFactory factory = XXHashFactory.fastestInstance();
            final StreamingXXHash64 hasher = factory.newStreamingHash64(0); // Using seed 0
            try (final FileInputStream fis = new FileInputStream(file)) {
                final byte[] buffer = new byte[8192];
                int read;
                while ((read = fis.read(buffer)) != -1) {
                    hasher.update(buffer, 0, read);
                }
            }

            return String.format("%016x", hasher.getValue());

        } catch (final IOException e) {
            System.err.println("Error calculating xxHash64 hash for " + file.getAbsolutePath() + ": " + e.getMessage());
            return "";
        }

    }

    // The reason stored in reports. Exception messages stay on stderr: a parser's message can quote
    // the document it was reading, and reports are kept and shared. Class names cannot.
    static String failureReason(final String description, final Throwable failure) {
        Throwable root = failure;
        // Bounded because a cycle in the cause chain would otherwise never end.
        for (int depth = 0; depth < 32 && root.getCause() != null; depth++) {
            root = root.getCause();
        }

        final String type = failure.getClass().getName();
        return root == failure
                ? description + " (" + type + ")"
                : description + " (" + type + ", caused by " + root.getClass().getName() + ")";
    }

    boolean processFile(final File inputFile, final List<DocumentProcessor> processors, final Policy policy, final PhinderReport report) {

        final Tika tika = new Tika();
        final String mimeType;

        try {
            mimeType = tika.detect(inputFile);
        } catch (final IOException e) {
            System.err.println("Error detecting file type for " + inputFile.getAbsolutePath() + ": " + e.getMessage());
            report.addFailedFile(inputFile.getAbsolutePath(), failureReason("Error detecting file type", e));
            return true;
        }

        final DocumentProcessor processor = processors.stream()
                .filter(p -> p.supports(mimeType, inputFile.getName()))
                .findFirst()
                .orElse(null);

        if (processor == null) {
            System.err.println("Unsupported file type: " + inputFile.getName());
            report.addFailedFile(inputFile.getAbsolutePath(), "Unsupported file type: " + mimeType);
            return true;
        }

        try {

            final List<Span> spans;
            final long wordCount;

            if (processor instanceof LogProcessor || processor instanceof CsvProcessor) {
                spans = processor.process(inputFile, policy, this);
                wordCount = processor.getWordCount(inputFile);
            } else {
                String text = processor.extractText(inputFile);
                if (text == null) text = "";

                final String combinedText = inputFile.getName() + "\n" + text;
                spans = findPii(combinedText, policy);
                wordCount = processor.countWords(text);
            }

            report.addFileResult(inputFile.getAbsolutePath(), spans, wordCount);

            System.out.println("PII found in " + inputFile.getName() + ":");
            if (spans.isEmpty()) {
                System.out.println(" - No PII found.");
            } else {
                for (final Span span : spans) {
                    System.out.printf(" - %s (type: %s, confidence: %.2f)\n",
                            span.getText(), span.getFilterType(), span.getConfidence());
                }
                System.out.printf("Risk Score: %.2f (%s)\n", report.getFileRiskScore(inputFile.getAbsolutePath()),
                        report.getFileRiskLevel(inputFile.getAbsolutePath()));
                System.out.printf("Magnitude Score: %.2f\n", report.getFileMagnitudeScore(inputFile.getAbsolutePath()));
                System.out.printf("Density Score: %.4f\n", report.getFileDensityScore(inputFile.getAbsolutePath()));
            }
            System.out.println();

        // LinkageError: a missing or incompatible native library, such as for OCR, fails this file, not the scan.
        } catch (final Exception | LinkageError e) {
            System.err.println("Error processing file " + inputFile.getAbsolutePath() + ": " + e.getMessage());
            report.addFailedFile(inputFile.getAbsolutePath(), failureReason("Processing failed", e));
            return true;
        }

        return false;

    }

    private void generateReport(final PhinderReport report) throws Exception {
        final ReportBuilder reportBuilder = new ReportBuilder();
        reportBuilder.build(report, mongoDbUri, new ReportOptions(sortBy, minRisk, top));
    }

    // Generate a starter redaction policy from the entity types the scan found and write it to the
    // requested file. The policy enables each detected type with a REDACT strategy; it is a starting
    // point to review, tune, and measure, not a guarantee that every value will be redacted.
    private void emitStarterPolicy(final PhinderReport report) throws IOException {

        final java.util.Set<String> detected = report.getAggregateCounts().keySet();
        final boolean asPhiSql = emitPolicyFile.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".phisql");

        final java.util.Set<String> enabled;
        final java.util.Set<String> unsupported;

        if (asPhiSql) {
            final StarterPolicyGenerator.PhiSqlResult result = StarterPolicyGenerator.generatePhiSql(detected);
            // Validate what we are about to write actually compiles, so Phinder never emits PhiSQL
            // that Philter or Phileas cannot load.
            if (!result.getPhiSql().isBlank()) {
                new ai.philterd.phisql.Compiler().compile(result.getPhiSql());
            }
            Files.writeString(emitPolicyFile.toPath(), result.getPhiSql());
            enabled = result.getEnabledTypes();
            unsupported = result.getUnsupportedTypes();
        } else {
            final StarterPolicyGenerator.Result result = StarterPolicyGenerator.generate(detected);
            Files.writeString(emitPolicyFile.toPath(), result.toJson());
            enabled = result.getEnabledTypes();
            unsupported = result.getUnsupportedTypes();
        }

        System.out.println();
        System.out.printf("Wrote a starter redaction policy (%s) to %s (%d entity type(s): %s).%n",
                asPhiSql ? "PhiSQL" : "JSON", emitPolicyFile.getAbsolutePath(), enabled.size(),
                String.join(", ", enabled));
        if (!unsupported.isEmpty()) {
            System.out.printf("Detected types with no direct policy mapping (skipped): %s.%n",
                    String.join(", ", unsupported));
        }
        System.out.println("This is a starter policy to review, tune, and measure (for example with "
                + "Philter Scope) before relying on it. Redaction is probabilistic; validate it "
                + "against your own data.");
    }

    public Policy createDefaultPolicy() throws IOException {

        final Policy policy = new Policy();
        final Identifiers identifiers = new Identifiers();

        final Age age = new Age();
        final AgeFilterStrategy ageFilterStrategy = new AgeFilterStrategy();
        ageFilterStrategy.setStrategy("REDACT");
        age.setAgeFilterStrategies(Collections.singletonList(ageFilterStrategy));
        identifiers.setAge(age);

        final BankRoutingNumber bankRoutingNumber = new BankRoutingNumber();
        final BankRoutingNumberFilterStrategy bankRoutingNumberFilterStrategy = new BankRoutingNumberFilterStrategy();
        bankRoutingNumberFilterStrategy.setStrategy("REDACT");
        bankRoutingNumber.setBankRoutingNumberFilterStrategies(Collections.singletonList(bankRoutingNumberFilterStrategy));
        identifiers.setBankRoutingNumber(bankRoutingNumber);

        final BitcoinAddress bitcoinAddress = new BitcoinAddress();
        final BitcoinAddressFilterStrategy bitcoinAddressFilterStrategy = new BitcoinAddressFilterStrategy();
        bitcoinAddressFilterStrategy.setStrategy("REDACT");
        bitcoinAddress.setBitcoinFilterStrategies(Collections.singletonList(bitcoinAddressFilterStrategy));
        identifiers.setBitcoinAddress(bitcoinAddress);

        final City city = new City();
        final ai.philterd.phileas.services.strategies.dynamic.CityFilterStrategy cityFilterStrategy = new ai.philterd.phileas.services.strategies.dynamic.CityFilterStrategy();
        cityFilterStrategy.setStrategy("REDACT");
        city.setCityFilterStrategies(Collections.singletonList(cityFilterStrategy));
        identifiers.setCity(city);

        final County county = new County();
        final ai.philterd.phileas.services.strategies.dynamic.CountyFilterStrategy countyFilterStrategy = new ai.philterd.phileas.services.strategies.dynamic.CountyFilterStrategy();
        countyFilterStrategy.setStrategy("REDACT");
        county.setCountyFilterStrategies(Collections.singletonList(countyFilterStrategy));
        identifiers.setCounty(county);

        final CreditCard creditCard = new CreditCard();
        final CreditCardFilterStrategy creditCardFilterStrategy = new CreditCardFilterStrategy();
        creditCardFilterStrategy.setStrategy("REDACT");
        creditCard.setCreditCardFilterStrategies(Collections.singletonList(creditCardFilterStrategy));
        identifiers.setCreditCard(creditCard);

        final Currency currency = new Currency();
        final CurrencyFilterStrategy currencyFilterStrategy = new CurrencyFilterStrategy();
        currencyFilterStrategy.setStrategy("REDACT");
        currency.setCurrencyFilterStrategies(Collections.singletonList(currencyFilterStrategy));
        identifiers.setCurrency(currency);

        final Date date = new Date();
        final DateFilterStrategy dateFilterStrategy = new DateFilterStrategy();
        dateFilterStrategy.setStrategy("REDACT");
        date.setDateFilterStrategies(Collections.singletonList(dateFilterStrategy));
        identifiers.setDate(date);

        final DriversLicense driversLicense = new DriversLicense();
        final DriversLicenseFilterStrategy driversLicenseFilterStrategy = new DriversLicenseFilterStrategy();
        driversLicenseFilterStrategy.setStrategy("REDACT");
        driversLicense.setDriversLicenseFilterStrategies(Collections.singletonList(driversLicenseFilterStrategy));
        identifiers.setDriversLicense(driversLicense);

        final Ein ein = new Ein();
        final EinFilterStrategy einFilterStrategy = new EinFilterStrategy();
        einFilterStrategy.setStrategy("REDACT");
        ein.setEinFilterStrategies(Collections.singletonList(einFilterStrategy));
        identifiers.setEin(ein);

        // An ITIN matches on the number's shape alone, so a scan keeps only the ranges the IRS issues,
        // which roughly halves how often an arbitrary nine-digit number counts.
        final Itin itin = new Itin();
        final ItinFilterStrategy itinFilterStrategy = new ItinFilterStrategy();
        itinFilterStrategy.setStrategy("REDACT");
        itin.setItinFilterStrategies(Collections.singletonList(itinFilterStrategy));
        itin.setOnlyValidRanges(true);
        identifiers.setItin(itin);

        // These count only with a fixed format (MBI, a device UDI) or after a cue word such as "MRN",
        // using Phileas's built-in patterns and cue words. Not enabled: NPI and DEA numbers, which
        // identify providers and match about one in ten arbitrary values in their format (any with a
        // valid check digit), and Canadian SINs, which match any nine digits that pass the Luhn check,
        // so an unformatted SSN that passes it would be reported as a SIN.
        final Mbi mbi = new Mbi();
        final MbiFilterStrategy mbiFilterStrategy = new MbiFilterStrategy();
        mbiFilterStrategy.setStrategy("REDACT");
        mbi.setMbiFilterStrategies(Collections.singletonList(mbiFilterStrategy));
        identifiers.setMbi(mbi);

        final HealthPlanMemberId healthPlanMemberId = new HealthPlanMemberId();
        final HealthPlanMemberIdFilterStrategy healthPlanMemberIdFilterStrategy = new HealthPlanMemberIdFilterStrategy();
        healthPlanMemberIdFilterStrategy.setStrategy("REDACT");
        healthPlanMemberId.setHealthPlanMemberIdFilterStrategies(Collections.singletonList(healthPlanMemberIdFilterStrategy));
        identifiers.setHealthPlanMemberId(healthPlanMemberId);

        final MedicalRecordNumber medicalRecordNumber = new MedicalRecordNumber();
        final MedicalRecordNumberFilterStrategy medicalRecordNumberFilterStrategy = new MedicalRecordNumberFilterStrategy();
        medicalRecordNumberFilterStrategy.setStrategy("REDACT");
        medicalRecordNumber.setMedicalRecordNumberFilterStrategies(Collections.singletonList(medicalRecordNumberFilterStrategy));
        identifiers.setMedicalRecordNumber(medicalRecordNumber);

        final DeviceIdentifier deviceIdentifier = new DeviceIdentifier();
        final DeviceIdentifierFilterStrategy deviceIdentifierFilterStrategy = new DeviceIdentifierFilterStrategy();
        deviceIdentifierFilterStrategy.setStrategy("REDACT");
        deviceIdentifier.setDeviceIdentifierFilterStrategies(Collections.singletonList(deviceIdentifierFilterStrategy));
        identifiers.setDeviceIdentifier(deviceIdentifier);

        final EmailAddress emailAddress = new EmailAddress();
        final EmailAddressFilterStrategy emailAddressFilterStrategy = new EmailAddressFilterStrategy();
        emailAddressFilterStrategy.setStrategy("REDACT");
        emailAddress.setEmailAddressFilterStrategies(Collections.singletonList(emailAddressFilterStrategy));
        identifiers.setEmailAddress(emailAddress);

        final FirstName firstName = new FirstName();
        final ai.philterd.phileas.services.strategies.dynamic.FirstNameFilterStrategy firstNameFilterStrategy = new ai.philterd.phileas.services.strategies.dynamic.FirstNameFilterStrategy();
        firstNameFilterStrategy.setStrategy("REDACT");
        firstName.setFirstNameFilterStrategies(Collections.singletonList(firstNameFilterStrategy));
        identifiers.setFirstName(firstName);

        final Hospital hospital = new Hospital();
        final ai.philterd.phileas.services.strategies.dynamic.HospitalFilterStrategy hospitalFilterStrategy = new ai.philterd.phileas.services.strategies.dynamic.HospitalFilterStrategy();
        hospitalFilterStrategy.setStrategy("REDACT");
        hospital.setHospitalFilterStrategies(Collections.singletonList(hospitalFilterStrategy));
        identifiers.setHospital(hospital);

        final IbanCode ibanCode = new IbanCode();
        final IbanCodeFilterStrategy ibanCodeFilterStrategy = new IbanCodeFilterStrategy();
        ibanCodeFilterStrategy.setStrategy("REDACT");
        ibanCode.setIbanCodeFilterStrategies(Collections.singletonList(ibanCodeFilterStrategy));
        identifiers.setIbanCode(ibanCode);

        final IpAddress ipAddress = new IpAddress();
        final IpAddressFilterStrategy ipAddressFilterStrategy = new IpAddressFilterStrategy();
        ipAddressFilterStrategy.setStrategy("REDACT");
        ipAddress.setIpAddressFilterStrategies(Collections.singletonList(ipAddressFilterStrategy));
        identifiers.setIpAddress(ipAddress);

        final MacAddress macAddress = new MacAddress();
        final MacAddressFilterStrategy macAddressFilterStrategy = new MacAddressFilterStrategy();
        macAddressFilterStrategy.setStrategy("REDACT");
        macAddress.setMacAddressFilterStrategies(Collections.singletonList(macAddressFilterStrategy));
        identifiers.setMacAddress(macAddress);

        final PassportNumber passportNumber = new PassportNumber();
        final PassportNumberFilterStrategy passportNumberFilterStrategy = new PassportNumberFilterStrategy();
        passportNumberFilterStrategy.setStrategy("REDACT");
        passportNumber.setPassportNumberFilterStrategies(Collections.singletonList(passportNumberFilterStrategy));
        identifiers.setPassportNumber(passportNumber);

        /*final PhEye person = new PhEye();
        final PhEyeFilterStrategy phEyeFilterStrategy = new PhEyeFilterStrategy();
        phEyeFilterStrategy.setStrategy("REDACT");
        person.setPhEyeFilterStrategies(Collections.singletonList(phEyeFilterStrategy));
        identifiers.setPerson(person);*/

        final PhoneNumber phoneNumber = new PhoneNumber();
        final PhoneNumberFilterStrategy phoneNumberFilterStrategy = new PhoneNumberFilterStrategy();
        phoneNumberFilterStrategy.setStrategy("REDACT");
        phoneNumber.setPhoneNumberFilterStrategies(Collections.singletonList(phoneNumberFilterStrategy));
        identifiers.setPhoneNumber(phoneNumber);

        final PhoneNumberExtension phoneNumberExtension = new PhoneNumberExtension();
        final PhoneNumberExtensionFilterStrategy phoneNumberExtensionFilterStrategy = new PhoneNumberExtensionFilterStrategy();
        phoneNumberExtensionFilterStrategy.setStrategy("REDACT");
        phoneNumberExtension.setPhoneNumberExtensionFilterStrategies(Collections.singletonList(phoneNumberExtensionFilterStrategy));
        identifiers.setPhoneNumberExtension(phoneNumberExtension);

        final Ssn ssn = new Ssn();
        final SsnFilterStrategy ssnFilterStrategy = new SsnFilterStrategy();
        ssnFilterStrategy.setStrategy("REDACT");
        ssn.setSsnFilterStrategies(Collections.singletonList(ssnFilterStrategy));
        identifiers.setSsn(ssn);

        final State state = new State();
        final ai.philterd.phileas.services.strategies.dynamic.StateFilterStrategy stateFilterStrategy = new ai.philterd.phileas.services.strategies.dynamic.StateFilterStrategy();
        stateFilterStrategy.setStrategy("REDACT");
        state.setStateFilterStrategies(Collections.singletonList(stateFilterStrategy));
        identifiers.setState(state);

        final StreetAddress streetAddress = new StreetAddress();
        final StreetAddressFilterStrategy streetAddressFilterStrategy = new StreetAddressFilterStrategy();
        streetAddressFilterStrategy.setStrategy("REDACT");
        streetAddress.setStreetAddressFilterStrategies(Collections.singletonList(streetAddressFilterStrategy));
        identifiers.setStreetAddress(streetAddress);

        final Surname surname = new Surname();
        final ai.philterd.phileas.services.strategies.dynamic.SurnameFilterStrategy surnameFilterStrategy = new ai.philterd.phileas.services.strategies.dynamic.SurnameFilterStrategy();
        surnameFilterStrategy.setStrategy("REDACT");
        surname.setSurnameFilterStrategies(Collections.singletonList(surnameFilterStrategy));
        identifiers.setSurname(surname);

        final TrackingNumber trackingNumber = new TrackingNumber();
        final TrackingNumberFilterStrategy trackingNumberFilterStrategy = new TrackingNumberFilterStrategy();
        trackingNumberFilterStrategy.setStrategy("REDACT");
        trackingNumber.setTrackingNumberFilterStrategies(Collections.singletonList(trackingNumberFilterStrategy));
        identifiers.setTrackingNumber(trackingNumber);

        final Url url = new Url();
        final UrlFilterStrategy urlFilterStrategy = new UrlFilterStrategy();
        urlFilterStrategy.setStrategy("REDACT");
        url.setUrlFilterStrategies(Collections.singletonList(urlFilterStrategy));
        identifiers.setUrl(url);

        final Vin vin = new Vin();
        final VinFilterStrategy vinFilterStrategy = new VinFilterStrategy();
        vinFilterStrategy.setStrategy("REDACT");
        vin.setVinFilterStrategies(Collections.singletonList(vinFilterStrategy));
        identifiers.setVin(vin);

        final ZipCode zipCode = new ZipCode();
        final ZipCodeFilterStrategy zipCodeFilterStrategy = new ZipCodeFilterStrategy();
        zipCodeFilterStrategy.setStrategy("REDACT");
        zipCode.setZipCodeFilterStrategies(Collections.singletonList(zipCodeFilterStrategy));
        identifiers.setZipCode(zipCode);

        policy.setIdentifiers(identifiers);

        return policy;

    }

    public List<Span> findPii(final String text, final Policy policy) throws Exception {
        if (filterService == null) {
            // Lazy initialization for cases like unit tests where call() isn't called
            final Properties properties = new Properties();
            final PhileasConfiguration phileasConfiguration = new PhileasConfiguration(properties);
            this.filterService = new PlainTextFilterService(
                    phileasConfiguration,
                    new DefaultContextService(),
                    new InMemoryVectorService(),
                    HttpClients.createDefault()
            );
        }

        final TextFilterResult response = filterService.filter(policy, "context", text);
        return response.getExplanation().appliedSpans();

    }

    public List<Span> findPii(final String text) throws Exception {
        return findPii(text, createDefaultPolicy());
    }

}

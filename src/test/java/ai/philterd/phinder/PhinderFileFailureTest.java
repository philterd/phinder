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

import ai.philterd.phinder.processors.DocumentProcessor;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import de.bwaldvogel.mongo.MongoServer;
import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import org.apache.commons.io.FileUtils;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

public class PhinderFileFailureTest {

    @TempDir
    Path tempDir;

    private static DocumentProcessor processorThrowing(final Error error) {
        return new DocumentProcessor() {
            @Override
            public String extractText(final File file) {
                throw error;
            }

            @Override
            public boolean supports(final String mimeType) {
                return true;
            }
        };
    }

    private boolean processWith(final Error error) throws Exception {
        final File file = tempDir.resolve("file.txt").toFile();
        FileUtils.writeStringToFile(file, "text", StandardCharsets.UTF_8);
        return new Phinder().processFile(file, List.of(processorThrowing(error)), null, new PhinderReport());
    }

    @Test
    public void testMissingNativeSymbolFailsOnlyTheFile() throws Exception {
        assertTrue(processWith(new UnsatisfiedLinkError("undefined symbol")));
    }

    // Once a class's static initializer has failed, each later use throws NoClassDefFoundError.
    @Test
    public void testPreviouslyFailedNativeClassFailsOnlyTheFile() throws Exception {
        assertTrue(processWith(new NoClassDefFoundError("Could not initialize class")));
    }

    @Test
    public void testOutOfMemoryErrorIsNotSwallowed() {
        assertThrows(OutOfMemoryError.class, () -> processWith(new OutOfMemoryError()));
    }

    @Test
    public void testFailureIsRecordedInTheReport() throws Exception {
        final File file = tempDir.resolve("file.txt").toFile();
        FileUtils.writeStringToFile(file, "text", StandardCharsets.UTF_8);
        final PhinderReport report = new PhinderReport();

        new Phinder().processFile(file, List.of(processorThrowing(new UnsatisfiedLinkError("undefined symbol"))), null, report);

        assertEquals("Processing failed (java.lang.UnsatisfiedLinkError)", report.getFailedFiles().get(file.getAbsolutePath()));
        assertTrue(report.getPerFileCounts().isEmpty());
    }

    @Test
    public void testExceptionMessagesDoNotReachTheReport() throws Exception {
        final File file = tempDir.resolve("file.txt").toFile();
        FileUtils.writeStringToFile(file, "text", StandardCharsets.UTF_8);
        final PhinderReport report = new PhinderReport();

        final IOException failure = new IOException("Bad token near 123-45-6789", new IllegalStateException("Jane Doe"));
        final DocumentProcessor processor = new DocumentProcessor() {
            @Override
            public String extractText(final File ignored) throws IOException {
                throw failure;
            }

            @Override
            public boolean supports(final String mimeType) {
                return true;
            }
        };

        new Phinder().processFile(file, List.of(processor), null, report);

        assertEquals("Processing failed (java.io.IOException, caused by java.lang.IllegalStateException)",
                report.getFailedFiles().get(file.getAbsolutePath()));
    }

    @Test
    public void testFailureReasonSurvivesCyclicCauseChain() {
        final Exception first = new Exception();
        final Exception second = new Exception(first);
        first.initCause(second);

        assertTrue(Phinder.failureReason("Processing failed", first).startsWith("Processing failed (java.lang.Exception"));
    }

    @Test
    public void testUnsupportedFileIsRecordedInTheReport() throws Exception {
        final File file = tempDir.resolve("file.txt").toFile();
        FileUtils.writeStringToFile(file, "text", StandardCharsets.UTF_8);
        final PhinderReport report = new PhinderReport();

        assertTrue(new Phinder().processFile(file, List.of(), null, report));

        assertEquals("Unsupported file type: text/plain", report.getFailedFiles().get(file.getAbsolutePath()));
    }

    @Test
    public void testFailedFileIsRetriedAndSucceededFileIsSkipped() throws Exception {
        final File good = tempDir.resolve("good.txt").toFile();
        final File corrupt = tempDir.resolve("corrupt.pdf").toFile();
        FileUtils.writeStringToFile(good, "Email: one@example.com", StandardCharsets.UTF_8);
        FileUtils.writeStringToFile(corrupt, "%PDF-1.4 not really a PDF", StandardCharsets.UTF_8);

        final MongoServer server = new MongoServer(new MemoryBackend());
        final InetSocketAddress address = server.bind();
        final String uri = "mongodb://" + address.getHostName() + ":" + address.getPort();

        try (ScanLog scanLog = new ScanLog(uri); MongoClient client = MongoClients.create(uri)) {

            final String[] args = {"-i", tempDir.toString(), "--skip-unchanged", "--mongodb", uri};

            assertEquals(1, new CommandLine(new Phinder()).execute(args));
            assertNotNull(scanLog.getFileHash(good.getAbsolutePath()));
            assertNull(scanLog.getFileHash(corrupt.getAbsolutePath()));

            // Still a failure on the second run, rather than skipped as unchanged.
            assertEquals(1, new CommandLine(new Phinder()).execute(args));

            final List<Document> reports = client.getDatabase("phinder").getCollection("reports").find().sort(new Document("timestamp", 1)).into(new java.util.ArrayList<>());
            assertEquals(2, reports.size());

            // Nothing is skipped on the first run; on the second, only the file that succeeded.
            assertEquals(0, reports.get(0).getInteger("skipped_files"));
            assertEquals(1, reports.get(1).getInteger("skipped_files"));

            for (final Document report : reports) {
                final List<Document> failed = report.getList("failed_files", Document.class);
                assertEquals(1, failed.size());
                assertEquals(corrupt.getAbsolutePath(), failed.get(0).getString("file_path"));
            }

        } finally {
            server.shutdown();
        }
    }

    @Test
    public void testNonRecursiveScanIgnoresSubdirectories() throws Exception {
        final Path child = Files.createDirectory(tempDir.resolve("child"));
        FileUtils.writeStringToFile(tempDir.resolve("top.txt").toFile(), "text", StandardCharsets.UTF_8);
        FileUtils.writeStringToFile(child.resolve("nested.txt").toFile(), "text", StandardCharsets.UTF_8);

        final File reportFile = new File("report.json");
        FileUtils.deleteQuietly(reportFile);

        assertEquals(0, new CommandLine(new Phinder()).execute("-i", tempDir.toString()));

        final String content = FileUtils.readFileToString(reportFile, StandardCharsets.UTF_8);
        assertTrue(content.contains("\"filesScanned\": 1"), content);
        assertTrue(content.contains("top.txt"), content);
    }

    @Test
    public void testUnreadableSubdirectoryDoesNotStopTheWalk() throws Exception {
        final Path locked = Files.createDirectory(tempDir.resolve("locked"));
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));

        try {
            // Permissions do not apply to root, so there is nothing to test there.
            assumeFalse(Files.isReadable(locked));

            // Directory order is unspecified, so use enough files that some would follow the locked
            // directory if the walk stopped there.
            for (int i = 0; i < 25; i++) {
                FileUtils.writeStringToFile(tempDir.resolve("file" + i + ".txt").toFile(), "text", StandardCharsets.UTF_8);
            }

            final File reportFile = new File("report.json");
            FileUtils.deleteQuietly(reportFile);

            assertEquals(1, new CommandLine(new Phinder()).execute("-i", tempDir.toString(), "-R"));

            final String content = FileUtils.readFileToString(reportFile, StandardCharsets.UTF_8);
            assertTrue(content.contains("\"filesScanned\": 25"), content);
            assertTrue(content.contains("\"filesFailed\": 1"), content);
            assertTrue(content.contains(locked.toAbsolutePath() + "\": \"Could not read (java.nio.file.AccessDeniedException)"), content);
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
        }
    }

}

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

import de.bwaldvogel.mongo.MongoServer;
import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The scan log and report history options as run from the command line. */
public class PhinderScanLogTest {

    @TempDir
    Path tempDir;

    private MongoServer server;
    private String uri;

    @BeforeEach
    public void setUp() {
        server = new MongoServer(new MemoryBackend());
        final InetSocketAddress address = server.bind();
        uri = "mongodb://" + address.getHostName() + ":" + address.getPort();
    }

    @AfterEach
    public void tearDown() {
        server.shutdown();
        new File("report.html").delete();
        new File("report.json").delete();
    }

    private static Phinder phinderWithEnvironment(final String environmentUri) {
        return new Phinder() {
            @Override
            String environmentMongoDbUri() {
                return environmentUri;
            }
        };
    }

    private File inputFile() throws Exception {
        final File input = tempDir.resolve("input.txt").toFile();
        FileUtils.writeStringToFile(input, "Email: one@example.com", StandardCharsets.UTF_8);
        return input;
    }

    @Test
    public void testEnvironmentVariableSuppliesUri() throws Exception {
        final File input = inputFile();

        final int exitCode = new CommandLine(phinderWithEnvironment(uri)).execute("-i", input.getAbsolutePath(), "--log");

        assertEquals(0, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertNotNull(scanLog.getFileHash(input.getAbsolutePath()));
            assertEquals(1, scanLog.getReportCount());
        }
    }

    @Test
    public void testMongoDbOptionOverridesEnvironmentVariable() throws Exception {
        final File input = inputFile();

        final int exitCode = new CommandLine(phinderWithEnvironment("mongodb://unused.invalid:1"))
                .execute("-i", input.getAbsolutePath(), "--log", "--mongodb", uri);

        assertEquals(0, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertNotNull(scanLog.getFileHash(input.getAbsolutePath()));
        }
    }

    @Test
    public void testReportHistoryWrittenWithoutScanLog() throws Exception {
        final File input = inputFile();

        final int exitCode = new CommandLine(phinderWithEnvironment(null)).execute("-i", input.getAbsolutePath(), "--mongodb", uri);

        assertEquals(0, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertNull(scanLog.getFileHash(input.getAbsolutePath()));
            assertEquals(1, scanLog.getReportCount());
        }
    }

    @Test
    public void testCleanWithoutInputKeepsReportHistory() throws Exception {
        final File input = inputFile();
        assertEquals(0, new CommandLine(phinderWithEnvironment(null)).execute("-i", input.getAbsolutePath(), "--log", "--mongodb", uri));

        final int exitCode = new CommandLine(phinderWithEnvironment(null)).execute("--clean", "--mongodb", uri);

        assertEquals(0, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertNull(scanLog.getFileHash(input.getAbsolutePath()));
            assertEquals(1, scanLog.getReportCount());
        }
    }

    @Test
    public void testCleanReportsWithoutInput() throws Exception {
        final File input = inputFile();
        assertEquals(0, new CommandLine(phinderWithEnvironment(null)).execute("-i", input.getAbsolutePath(), "--log", "--mongodb", uri));

        final int exitCode = new CommandLine(phinderWithEnvironment(null)).execute("--clean-reports", "--mongodb", uri);

        assertEquals(0, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertNotNull(scanLog.getFileHash(input.getAbsolutePath()));
            assertEquals(0, scanLog.getReportCount());
        }
    }

    @Test
    public void testCleanWithInputCleansThenScans() throws Exception {
        final File input = inputFile();
        try (ScanLog scanLog = new ScanLog(uri)) {
            scanLog.putFileHash("/no/longer/present.txt", "abc");
        }

        final int exitCode = new CommandLine(phinderWithEnvironment(null)).execute("-i", input.getAbsolutePath(), "--clean", "--mongodb", uri);

        assertEquals(0, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertNull(scanLog.getFileHash("/no/longer/present.txt"));
            assertNotNull(scanLog.getFileHash(input.getAbsolutePath()));
            assertEquals(1, scanLog.getReportCount());
        }
    }

    @Test
    public void testCleanWithInvalidPolicyLeavesLogUntouched() throws Exception {
        final File input = inputFile();
        try (ScanLog scanLog = new ScanLog(uri)) {
            scanLog.putFileHash(input.getAbsolutePath(), "abc");
        }

        final int exitCode = new CommandLine(phinderWithEnvironment(null))
                .execute("-i", input.getAbsolutePath(), "--clean", "-p", tempDir.resolve("missing.json").toString(), "--mongodb", uri);

        assertEquals(1, exitCode);
        try (ScanLog scanLog = new ScanLog(uri)) {
            assertEquals("abc", scanLog.getFileHash(input.getAbsolutePath()));
        }
    }

    @Test
    public void testMissingInputWithoutCleanFails() {
        assertEquals(2, new CommandLine(phinderWithEnvironment(null)).execute("--log", "--mongodb", uri));
    }

    @Test
    public void testCleanWithoutUriFails() {
        assertEquals(1, new CommandLine(phinderWithEnvironment(null)).execute("--clean"));
    }
}

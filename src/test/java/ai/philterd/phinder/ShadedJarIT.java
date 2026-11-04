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

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.apache.commons.io.FileUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the packaged jar, which is what users get. Shading can break a parser that works on the test
 * classpath, as when merging dropped the POI service files that handle .xlsx and .ppt.
 */
public class ShadedJarIT {

    private static final String TEXT = "Contact shaded-jar@example.com for details.";
    private static final List<String> FILES = List.of(
            "sample.xlsx", "sample.xls", "sample.pptx", "sample.ppt", "sample.docx",
            "sample.pdf", "sample.rtf", "sample.csv", "sample.txt", "sample.eml", "sample.msg");

    @TempDir
    static Path tempDir;

    private static JsonObject report;
    private static int exitCode;
    private static Path input;

    @BeforeAll
    public static void scanSampleFiles() throws Exception {
        input = Files.createDirectory(tempDir.resolve("input"));
        writeSampleFiles();

        final Path output = Files.createDirectory(tempDir.resolve("output"));
        final String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();

        final Process process = new ProcessBuilder(java, "-jar", System.getProperty("phinder.jar"), "-i", input.toString())
                .directory(output.toFile())
                .redirectErrorStream(true)
                .redirectOutput(output.resolve("console.txt").toFile())
                .start();

        assertTrue(process.waitFor(2, TimeUnit.MINUTES), "The scan did not finish.");
        exitCode = process.exitValue();

        final String json = Files.readString(output.resolve("report.json"), StandardCharsets.UTF_8);
        report = new Gson().fromJson(json, JsonObject.class);
    }

    @Test
    public void testEveryFormatScansWithoutFailure() {
        assertEquals(new JsonObject(), report.getAsJsonObject("failedFiles"));
        assertEquals(0, exitCode);
    }

    @Test
    public void testPiiIsFoundInEveryFormat() {
        final JsonObject details = report.getAsJsonObject("perFileDetails");

        for (final String name : FILES) {
            final JsonObject file = details.getAsJsonObject(input.resolve(name).toString());
            assertTrue(file != null && file.getAsJsonObject("counts").has("email-address"), "No email address found in " + name);
        }
    }

    private static void writeSampleFiles() throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); FileOutputStream out = stream("sample.xlsx")) {
            workbook.createSheet().createRow(0).createCell(0).setCellValue(TEXT);
            workbook.write(out);
        }
        try (HSSFWorkbook workbook = new HSSFWorkbook(); FileOutputStream out = stream("sample.xls")) {
            workbook.createSheet().createRow(0).createCell(0).setCellValue(TEXT);
            workbook.write(out);
        }
        try (XMLSlideShow slides = new XMLSlideShow(); FileOutputStream out = stream("sample.pptx")) {
            slides.createSlide().createTextBox().setText(TEXT);
            slides.write(out);
        }
        try (HSLFSlideShow slides = new HSLFSlideShow(); FileOutputStream out = stream("sample.ppt")) {
            slides.createSlide().createTextBox().setText(TEXT);
            slides.write(out);
        }
        try (XWPFDocument document = new XWPFDocument(); FileOutputStream out = stream("sample.docx")) {
            document.createParagraph().createRun().setText(TEXT);
            document.write(out);
        }
        try (PDDocument document = new PDDocument()) {
            final PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText(TEXT);
                content.endText();
            }
            document.save(input.resolve("sample.pdf").toFile());
        }

        write("sample.rtf", "{\\rtf1\\ansi " + TEXT + "}");
        write("sample.csv", "name,note\nexample,\"" + TEXT + "\"\n");
        write("sample.txt", TEXT);
        write("sample.eml", "From: sender@example.org\nTo: reader@example.org\nSubject: Hello\nContent-Type: text/plain\n\n" + TEXT + "\n");
        writeMsg();
    }

    // A minimal Outlook message: POI can read this format but has no API for writing one.
    private static void writeMsg() throws IOException {
        // Filetime for 2023-11-14, for the three date properties the parser requires.
        final long filetime = (1700000000L + 11644473600L) * 10000000L;

        final ByteBuffer properties = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN);
        int offset = 32;
        for (final int tag : new int[] {0x00390040, 0x30070040, 0x30080040}) {
            properties.putInt(offset, tag).putInt(offset + 4, 6).putLong(offset + 8, filetime);
            offset += 16;
        }

        try (POIFSFileSystem fileSystem = new POIFSFileSystem(); FileOutputStream out = stream("sample.msg")) {
            final var root = fileSystem.getRoot();
            root.createDocument("__properties_version1.0", new ByteArrayInputStream(properties.array()));
            root.createDocument("__substg1.0_001A001F", utf16("IPM.Note"));
            root.createDocument("__substg1.0_0037001F", utf16("Hello"));
            root.createDocument("__substg1.0_0065001F", utf16("sender@example.org"));
            root.createDocument("__substg1.0_0C1F001F", utf16("sender@example.org"));
            root.createDocument("__substg1.0_007D001F", utf16("Date: Tue, 14 Nov 2023 22:13:20 +0000\r\nFrom: sender@example.org\r\nSubject: Hello\r\n"));
            root.createDocument("__substg1.0_1000001F", utf16(TEXT));
            fileSystem.writeFilesystem(out);
        }
    }

    private static ByteArrayInputStream utf16(final String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_16LE));
    }

    private static FileOutputStream stream(final String name) throws IOException {
        return new FileOutputStream(input.resolve(name).toFile());
    }

    private static void write(final String name, final String content) throws IOException {
        final File file = input.resolve(name).toFile();
        FileUtils.writeStringToFile(file, content, StandardCharsets.UTF_8);
    }

}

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
package ai.philterd.phinder.processors;

import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDFormContentStream;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDInlineImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class PdfProcessorTest {

    @TempDir
    Path tempDir;

    @Test
    public void testSupports() {
        final PdfProcessor processor = new PdfProcessor();
        assertTrue(processor.supports("application/pdf"));
        assertFalse(processor.supports("text/plain"));
    }

    @Test
    public void testExtractText() throws Exception {
        final File pdfFile = tempDir.resolve("test.pdf").toFile();
        final String content = "Email: test-pdf@example.com";

        try (final PDDocument document = new PDDocument()) {
            final PDPage page = new PDPage();
            document.addPage(page);
            try (final PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                contentStream.beginText();
                contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                contentStream.newLineAtOffset(100, 700);
                contentStream.showText(content);
                contentStream.endText();
            }
            document.save(pdfFile);
        }

        final PdfProcessor processor = new PdfProcessor();
        final String extracted = processor.extractText(pdfFile);
        assertTrue(extracted.contains(content));
    }

    @Test
    public void testWordCount() throws Exception {
        final File pdfFile = tempDir.resolve("test.pdf").toFile();
        try (final PDDocument document = new PDDocument()) {
            final PDPage page = new PDPage();
            document.addPage(page);
            try (final PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                contentStream.beginText();
                contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                contentStream.newLineAtOffset(100, 700);
                contentStream.showText("One two three four five.");
                contentStream.endText();
            }
            document.save(pdfFile);
        }

        final PdfProcessor processor = new PdfProcessor();
        assertEquals(5, processor.getWordCount(pdfFile));
    }

    private static final String LONG_TEXT = "This page has ordinary selectable text on it.";

    private static final class CountingOcrProcessor extends PdfProcessor {
        private int calls = 0;

        @Override
        String ocrPage(final BufferedImage image) {
            calls++;
            return "OCR" + calls;
        }
    }

    private interface PageContent {
        void write(PDDocument document, PDPageContentStream stream) throws IOException;
    }

    private static PageContent text(final String content) {
        return (document, stream) -> {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
            stream.newLineAtOffset(100, 700);
            stream.showText(content);
            stream.endText();
        };
    }

    private static PDImageXObject image(final PDDocument document) throws IOException {
        return LosslessFactory.createFromImage(document, new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB));
    }

    private static final PageContent IMAGE = (document, stream) -> stream.drawImage(image(document), 50, 50);

    private static final PageContent NOTHING = (document, stream) -> { };

    private File pdf(final PageContent... pages) throws IOException {
        final File file = tempDir.resolve("pages.pdf").toFile();
        try (final PDDocument document = new PDDocument()) {
            for (final PageContent content : pages) {
                final PDPage page = new PDPage();
                document.addPage(page);
                try (final PDPageContentStream stream = new PDPageContentStream(document, page)) {
                    content.write(document, stream);
                }
            }
            document.save(file);
        }
        return file;
    }

    @Test
    public void testScannedPageInMixedPdfIsReadInPageOrder() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();

        final String extracted = processor.extractText(pdf(text(LONG_TEXT), IMAGE, text("Last page has text too.")));

        assertEquals(1, processor.calls);
        assertTrue(extracted.indexOf(LONG_TEXT) < extracted.indexOf("OCR1"), extracted);
        assertTrue(extracted.indexOf("OCR1") < extracted.indexOf("Last page"), extracted);
    }

    @Test
    public void testScannedPageWithFewCharactersIsRead() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();
        final PageContent numberedScan = (document, stream) -> {
            IMAGE.write(document, stream);
            text("12").write(document, stream);
        };

        processor.extractText(pdf(text(LONG_TEXT), numberedScan));

        assertEquals(1, processor.calls);
    }

    @Test
    public void testInlineImageIsDetected() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();
        final PageContent inline = (document, stream) -> {
            final COSDictionary parameters = new COSDictionary();
            parameters.setInt(COSName.W, 1);
            parameters.setInt(COSName.H, 1);
            parameters.setInt(COSName.BPC, 8);
            parameters.setItem(COSName.CS, COSName.DEVICEGRAY);
            stream.drawImage(new PDInlineImage(parameters, new byte[] {0}, null), 50, 50);
        };

        processor.extractText(pdf(text(LONG_TEXT), inline));

        assertEquals(1, processor.calls);
    }

    @Test
    public void testImageNestedInFormIsDetected() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();
        final PageContent nested = (document, stream) -> {
            final PDFormXObject form = new PDFormXObject(document);
            form.setBBox(new PDRectangle(100, 100));
            form.setResources(new PDResources());
            try (final PDFormContentStream formStream = new PDFormContentStream(form)) {
                formStream.drawImage(image(document), 0, 0);
            }
            stream.drawForm(form);
        };

        processor.extractText(pdf(text(LONG_TEXT), nested));

        assertEquals(1, processor.calls);
    }

    @Test
    public void testPageWithoutImageIsNotOcred() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();

        final String extracted = processor.extractText(pdf(text(LONG_TEXT), text("12"), NOTHING));

        assertEquals(0, processor.calls);
        assertTrue(extracted.contains(LONG_TEXT), extracted);
        assertTrue(extracted.contains("12"), extracted);
    }

    @Test
    public void testPageWithNoContentStreamKeepsPageAlignment() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();
        final File file = tempDir.resolve("no-contents.pdf").toFile();

        try (final PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            for (final PageContent content : List.of(text(LONG_TEXT), IMAGE)) {
                final PDPage page = new PDPage();
                document.addPage(page);
                try (final PDPageContentStream stream = new PDPageContentStream(document, page)) {
                    content.write(document, stream);
                }
            }
            document.save(file);
        }

        final String extracted = processor.extractText(file);

        assertEquals(1, processor.calls);
        assertTrue(extracted.indexOf(LONG_TEXT) < extracted.indexOf("OCR1"), extracted);
    }

    @Test
    public void testDocumentWithoutTextLayerIsOcredOnEveryPage() throws Exception {
        final CountingOcrProcessor processor = new CountingOcrProcessor();

        processor.extractText(pdf(IMAGE, NOTHING, IMAGE));

        assertEquals(3, processor.calls);
    }

    @Test
    public void testOcrFailureFailsTheFile() throws Exception {
        final PdfProcessor processor = new PdfProcessor() {
            @Override
            String ocrPage(final BufferedImage image) throws IOException {
                throw new IOException("no OCR");
            }
        };

        final File file = pdf(text(LONG_TEXT), IMAGE);

        assertThrows(IOException.class, () -> processor.extractText(file));
    }
}

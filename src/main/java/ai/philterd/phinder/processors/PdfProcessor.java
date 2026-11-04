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

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFStreamEngine;
import org.apache.pdfbox.contentstream.operator.DrawObject;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorName;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;

public class PdfProcessor implements DocumentProcessor {

    private static final List<String> ACCEPTABLE_MIME_TYPES = Arrays.asList("application/pdf");

    // Below this many characters, a page or document is treated as having no usable text layer.
    private static final int MIN_TEXT_LENGTH = 10;

    @Override
    public String extractText(final File file) throws IOException {
        try (final PDDocument document = Loader.loadPDF(file)) {

            final PageTextStripper stripper = new PageTextStripper(document.getNumberOfPages());
            final boolean noTextLayer = stripper.getText(document).trim().length() < MIN_TEXT_LENGTH;

            final PDFRenderer renderer = new PDFRenderer(document);
            final StringBuilder text = new StringBuilder();
            for (int i = 0; i < stripper.pageTexts.length; i++) {
                final String pageText = stripper.pageTexts[i];
                text.append(pageText);

                // A page with little text and no image, such as a bare page number, has nothing to
                // OCR. Skipping it keeps text PDFs scannable where Tesseract is not installed.
                if (pageText.trim().length() < MIN_TEXT_LENGTH && (noTextLayer || containsImage(document.getPage(i)))) {
                    final String ocrText = ocrPage(renderer.renderImageWithDPI(i, 300));
                    if (ocrText != null) {
                        text.append(ocrText);
                    }
                }
            }

            return text.toString();
        }
    }

    String ocrPage(final BufferedImage image) throws IOException {
        return OcrUtil.extractText(image);
    }

    private static boolean containsImage(final PDPage page) throws IOException {
        final ImageDetector detector = new ImageDetector();
        detector.processPage(page);
        return detector.found;
    }

    // Splits the text by page in one pass. Calling getText per page would rewalk the page tree each
    // time, which is quadratic in the page count.
    private static final class PageTextStripper extends PDFTextStripper {

        private final String[] pageTexts;
        private int offset = 0;

        private PageTextStripper(final int pageCount) {
            pageTexts = new String[pageCount];
            Arrays.fill(pageTexts, "");
        }

        // Not called for a page with no content, which keeps its empty string.
        @Override
        protected void endPage(final PDPage page) throws IOException {
            final StringBuffer buffer = ((StringWriter) getOutput()).getBuffer();
            pageTexts[getCurrentPageNo() - 1] = buffer.substring(offset);
            offset = buffer.length();
            super.endPage(page);
        }

    }

    // Finds images drawn by the page, including inline images and images nested in form XObjects.
    private static final class ImageDetector extends PDFStreamEngine {

        private boolean found;

        private ImageDetector() {
            addOperator(new DrawObject(this));
        }

        @Override
        protected void processOperator(final Operator operator, final List<COSBase> operands) throws IOException {
            if (found) {
                return;
            }

            final String name = operator.getName();
            if (OperatorName.BEGIN_INLINE_IMAGE.equals(name)
                    || (OperatorName.DRAW_OBJECT.equals(name) && !operands.isEmpty()
                    && operands.get(0) instanceof COSName xObject && getResources().isImageXObject(xObject))) {
                found = true;
                return;
            }

            super.processOperator(operator, operands);
        }

    }

    @Override
    public boolean supports(final String mimeType) {
        return mimeType != null && ACCEPTABLE_MIME_TYPES.stream().anyMatch(mimeType::equalsIgnoreCase);
    }

}

# Supported File Types

Phinder identifies PII in both the file contents and the file name.

| Category | Extensions | Notes |
|----------|------------|-------|
| **Plain Text** | `.txt`, `.md` | Markdown is supported. |
| **Documents** | `.pdf`, `.docx`, `.doc`, `.rtf` | Scanned PDFs require Tesseract OCR installed. |
| **Spreadsheets** | `.xlsx`, `.xls`, `.csv` | CSV delimiter and quoting can be customized. |
| **Presentations** | `.pptx`, `.ppt` | Extracts from slides, notes, and comments. |
| **Email** | `.eml`, `.msg` | Extracts subject, sender, and body. |
| **Logs** | `.log` | Processed line-by-line for memory efficiency. |
| **Images** | `.png`, `.jpg`, `.jpeg` | Requires Tesseract OCR installed. |

!!! note
    Processing images and scanned PDFs requires `tesseract-ocr` to be installed on your system. Without it, those files are listed in the report as files that could not be scanned.

Phinder decides whether to use OCR page by page. A PDF page is sent to OCR when it yields fewer than 10 characters of text and contains an image, so a PDF can mix text pages and scanned pages. If OCR is unavailable for such a page, the whole file is reported as not scanned.

!!! warning
    A page that yields 10 or more characters of text is not sent to OCR, even if it also contains a scanned image. For example, a scanned page with a text stamp such as a Bates number is read only as far as its text layer.

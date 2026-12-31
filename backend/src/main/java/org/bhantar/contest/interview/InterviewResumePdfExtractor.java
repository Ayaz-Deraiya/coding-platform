package org.bhantar.contest.interview;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Component
public class InterviewResumePdfExtractor {
    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int MAX_PAGES = 30;
    private static final int MAX_TEXT_CHARACTERS = 20_000;
    private static final byte[] PDF_HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    public String extract(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_FILE_BYTES) {
            throw invalidPdf();
        }
        String filename = file.getOriginalFilename();
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw invalidPdf();
        }
        String contentType = file.getContentType();
        if (contentType != null && !contentType.isBlank()
                && !contentType.equalsIgnoreCase("application/pdf")
                && !contentType.equalsIgnoreCase("application/octet-stream")) {
            throw invalidPdf();
        }

        try {
            byte[] bytes = file.getBytes();
            if (bytes.length < PDF_HEADER.length || bytes.length > MAX_FILE_BYTES
                    || !startsWithPdfHeader(bytes)) {
                throw invalidPdf();
            }
            try (PDDocument document = Loader.loadPDF(bytes, "", null, null,
                    IOUtils.createTempFileOnlyStreamCache())) {
                if (document.isEncrypted() || document.getNumberOfPages() < 1
                        || document.getNumberOfPages() > MAX_PAGES) {
                    throw invalidPdf();
                }
                BoundedTextWriter text = new BoundedTextWriter(MAX_TEXT_CHARACTERS + MAX_PAGES * 2 + 2);
                new PDFTextStripper().writeText(document, text);
                String extracted = text.toString().trim();
                if (extracted.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "The PDF must contain selectable resume text.");
                }
                if (extracted.length() > MAX_TEXT_CHARACTERS) {
                    throw textLimitExceeded();
                }
                return extracted;
            }
        } catch (TextLimitExceededException exception) {
            throw textLimitExceeded();
        } catch (IOException exception) {
            throw invalidPdf();
        }
    }

    private static boolean startsWithPdfHeader(byte[] bytes) {
        for (int index = 0; index < PDF_HEADER.length; index++) {
            if (bytes[index] != PDF_HEADER[index]) return false;
        }
        return true;
    }

    private static ResponseStatusException invalidPdf() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Choose a valid PDF file no larger than 10 MB.");
    }

    private static ResponseStatusException textLimitExceeded() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "The extracted resume text exceeds the 20,000-character limit.");
    }

    private static final class BoundedTextWriter extends Writer {
        private final int limit;
        private final StringBuilder value = new StringBuilder();

        private BoundedTextWriter(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(char[] characters, int offset, int length) throws IOException {
            if (value.length() + length > limit) throw new TextLimitExceededException();
            value.append(characters, offset, length);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}

        @Override
        public String toString() {
            return value.toString();
        }
    }

    private static final class TextLimitExceededException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}

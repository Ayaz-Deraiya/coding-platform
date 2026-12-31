package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

class InterviewResumePdfExtractorTest {
    private final InterviewResumePdfExtractor extractor = new InterviewResumePdfExtractor();

    @Test
    void extractsTextFromValidPdf() throws Exception {
        byte[] pdf = createPdf(1, "Backend engineer resume");
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf", pdf);

        assertEquals("Backend engineer resume", extractor.extract(upload));
    }

    @Test
    void acceptsThirtyPages() throws Exception {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                createPdf(30, "Resume text"));

        assertEquals("Resume text", extractor.extract(upload));
    }

    @Test
    void acceptsTwentyThousandExtractedCharacters() throws Exception {
        String text = "x".repeat(20_000);
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                createPdf(1, text));

        assertEquals(text, extractor.extract(upload));
    }

    @Test
    void rejectsMoreThanThirtyPages() throws Exception {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                createPdf(31, "Resume text"));

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    @Test
    void rejectsExtractedTextOverLimit() throws Exception {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                createPdf(1, "x".repeat(20_001)));

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    @Test
    void rejectsFilesOverTenMegabytes() {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                new byte[10 * 1024 * 1024 + 1]);

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    @Test
    void rejectsNonPdfEvenWhenNamedPdf() {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                "not a PDF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    @Test
    void rejectsNonPdfExtension() {
        var upload = new MockMultipartFile("resume", "resume.docx", "application/pdf",
                "%PDF-test".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    @Test
    void rejectsNonPdfMediaType() throws Exception {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/msword",
                createPdf(1, "Resume text"));

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    @Test
    void rejectsPdfWithoutSelectableText() throws Exception {
        var upload = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
                createPdf(1, ""));

        assertThrows(ResponseStatusException.class, () -> extractor.extract(upload));
    }

    private static byte[] createPdf(int pageCount, String text) throws Exception {
        try (PDDocument document = new PDDocument();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int index = 0; index < pageCount; index++) {
                PDPage page = new PDPage();
                document.addPage(page);
                if (index == 0 && !text.isEmpty()) {
                    try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                        content.beginText();
                        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        content.newLineAtOffset(50, 700);
                        content.showText(text);
                        content.endText();
                    }
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}

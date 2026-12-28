package com.ray.rag.service;

import com.ray.rag.service.loader.DocxParser;
import com.ray.rag.service.loader.MarkdownParser;
import com.ray.rag.service.loader.ParseResult;
import com.ray.rag.service.loader.PdfParser;
import com.ray.rag.service.loader.TxtParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentLoaderServiceTest {

    private DocumentLoaderService loaderService;

    @BeforeEach
    void setUp() {
        loaderService = new DocumentLoaderService(List.of(
                new TxtParser(),
                new MarkdownParser(),
                new PdfParser(org.mockito.Mockito.mock(VisionService.class)),
                new DocxParser()
        ));
    }

    @Test
    void parsesTxtFile() {
        String text = "Employee handbook\nSpring Boot development guide";
        InputStream input = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));

        ParseResult result = loaderService.load(input, "hr-handbook.txt");

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFullText()).isNotBlank().contains("Spring Boot");
        assertThat(result.getTotalPages()).isEqualTo(1);
    }

    @Test
    void parsesPdfFile() throws Exception {
        try (InputStream input = new ByteArrayInputStream(createPdf("PDF parsing works"))) {
            ParseResult result = loaderService.load(input, "policy.pdf");

            assertThat(result.isSuccess()).isTrue();
            assertThat(result.getFullText()).contains("PDF parsing works");
            assertThat(result.getTotalPages()).isEqualTo(1);
        }
    }

    @Test
    void parsesDocxFile() throws Exception {
        try (InputStream input = new ByteArrayInputStream(createDocx("DOCX parsing works"))) {
            ParseResult result = loaderService.load(input, "policy.docx");

            assertThat(result.isSuccess()).isTrue();
            assertThat(result.getFullText()).contains("DOCX parsing works");
            assertThat(result.getPages()).hasSize(1);
        }
    }

    @Test
    void parsesMarkdownFile() {
        String markdown = "# Employee handbook\n\n**Markdown parsing works.**";
        InputStream input = new ByteArrayInputStream(markdown.getBytes(StandardCharsets.UTF_8));

        ParseResult result = loaderService.load(input, "hr-handbook.md");

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFullText())
                .contains("Employee handbook")
                .contains("Markdown parsing works.")
                .doesNotContain("**");
    }

    @Test
    void returnsFailureForUnsupportedFileType() {
        ParseResult result = loaderService.load(InputStream.nullInputStream(), "test.xyz");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorMsg()).contains("不支持的文件类型");
        assertThat(result.getPages()).isEmpty();
    }

    private byte[] createPdf(String text) throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 720);
                content.showText(text);
                content.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private byte[] createDocx(String text) throws Exception {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText(text);
            document.write(output);
            return output.toByteArray();
        }
    }
}

package com.ray.rag.service.loader;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@Slf4j
public class PdfParser implements DocumentParser {
    private final com.ray.rag.service.VisionService vision;

    public PdfParser(com.ray.rag.service.VisionService vision) { this.vision = vision; }


    // 识别章节标题：以"第X章"/"第X节"/"一、"/"1."等开头的行
    private static final Pattern HEADING_PATTERN =
            Pattern.compile("^(第[一二三四五六七八九十百\\d]+[章节]|[一二三四五六七八九十]+、|\\d+\\.)\\s*.+");

    @Override
    public String supportedType() {
        return "PDF";
    }

    @Override
    public ParseResult parse(InputStream inputStream, String fileName) {
        // PDFBox 3.x 弃用了 PDDocument.load(InputStream)，改用 Loader.loadPDF()
        try (PDDocument document = Loader.loadPDF(inputStream.readAllBytes())) {
            int totalPages = document.getNumberOfPages();
            List<ParseResult.PageContent> pages = new ArrayList<>();

            int scans = 0;
            var renderer = new org.apache.pdfbox.rendering.PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);  // 按位置排序，处理多栏布局

            for (int pageNum = 1; pageNum <= totalPages; pageNum++) {
                try {
                    stripper.setStartPage(pageNum);
                    stripper.setEndPage(pageNum);
                    String text = stripper.getText(document);
                    text = cleanText(text);

                    boolean scanned = text.isBlank();
                    if (scanned) {
                        if (!vision.ocrEnabled()) continue;
                        if (++scans > 30) return ParseResult.failure("单次最多 OCR 30 页");
                        var box = document.getPage(pageNum-1).getCropBox();
                        float size = Math.max(box.getWidth(),box.getHeight());
                        if (!Float.isFinite(size) || size<=0) return ParseResult.failure("无效页面");
                        var image = renderer.renderImage(pageNum-1,Math.min(2f,2048f/size));
                        text = cleanText(vision.ocr(vision.encode(image)));
                        if (text.isBlank()) continue;
                    }

                    pages.add(ParseResult.PageContent.builder()
                            .pageNum(pageNum)
                            .text(text)
                            .sectionTitle(scanned ? "OCR" : detectHeading(text))
                            .build());

                } catch (Exception e) {
                    return ParseResult.failure("第"+pageNum+"页解析失败");
                }
            }

            if (pages.isEmpty()) {
                return ParseResult.failure("PDF 解析后无有效文本内容，可能是纯图片 PDF，需要 OCR 处理");
            }

            log.info("[PDF解析] 文件={}，总页数={}，有效页数={}", fileName, totalPages, pages.size());

            return ParseResult.builder()
                    .success(true)
                    .pages(pages)
                    .totalPages(totalPages)
                    .title(extractTitle(pages))
                    .build();

        } catch (Exception e) {
            log.error("[PDF解析] 文件={}，解析失败：{}", fileName, e.getMessage(), e);
            return ParseResult.failure("PDF 解析失败：" + e.getMessage());
        }
    }

    /** 清理 PDF 解析出的文本：去除多余空白、修复换行、去掉 NUL 等非法控制字符 */
    private String cleanText(String raw) {
        if (raw == null) return "";
        return raw
                .replace("\0", "")                                  // PostgreSQL TEXT 列不允许 NUL 字节
                .replaceAll("\\r\\n", "\n")
                .replaceAll("\\r", "\n")
                .replaceAll("[ \\t]+", " ")          // 多个空格合并
                .replaceAll("\\n{3,}", "\n\n")        // 多个空行合并为两个
                .strip();
    }

    /** 从文本开头几行识别章节标题 */
    private String detectHeading(String text) {
        String[] lines = text.split("\n");
        for (int i = 0; i < Math.min(3, lines.length); i++) {
            String line = lines[i].strip();
            if (line.length() > 2 && line.length() < 50) {
                Matcher m = HEADING_PATTERN.matcher(line);
                if (m.matches()) return line;
            }
        }
        return null;
    }

    /** 取第一页文本的第一行作为文档标题 */
    private String extractTitle(List<ParseResult.PageContent> pages) {
        if (pages.isEmpty()) return null;
        String firstPageText = pages.get(0).getText();
        String[] lines = firstPageText.split("\n");
        for (String line : lines) {
            line = line.strip();
            if (!line.isBlank() && line.length() < 100) {
                return line;
            }
        }
        return null;
    }
}
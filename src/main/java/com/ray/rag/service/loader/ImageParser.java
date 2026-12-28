package com.ray.rag.service.loader;

import com.ray.rag.service.VisionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.io.InputStream;
import java.util.List;

@Component
@RequiredArgsConstructor
public class ImageParser implements DocumentParser {
    private final VisionService vision;
    public String supportedType() { return "IMAGE"; }
    public ParseResult parse(InputStream in, String name) {
        if (!vision.ocrEnabled()) return ParseResult.failure("未开启 OCR");
        try {
            String text = vision.ocr(vision.normalize(in.readNBytes(5242881)));
            if (text.isBlank()) return ParseResult.failure("未识别到文本");
            var page = ParseResult.PageContent.builder().pageNum(1).sectionTitle("OCR").text(text).build();
            return ParseResult.builder().success(true).pages(List.of(page)).totalPages(1).title(name).build();
        } catch (Exception e) { return ParseResult.failure("图片识别失败"); }
    }
}

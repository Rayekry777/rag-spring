package com.ray.rag.config;


import com.ray.rag.entity.KbDocument;
import com.ray.rag.repository.KbDocumentRepository;
import com.ray.rag.service.DocumentLoaderService;
import com.ray.rag.service.IndexService;
import com.ray.rag.service.loader.ParseResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 开发环境数据初始化器，仅在 dev profile 下执行。
 * 把放在 src/test/resources/test-docs/ 下的样本文档插入数据库并触发索引。
 */
@Component
@Profile("dev")
@RequiredArgsConstructor
@Slf4j
public class DataInitializer implements ApplicationRunner {

    private final KbDocumentRepository documentRepository;
    private final IndexService indexService;
    private final DocumentLoaderService loaderService;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (documentRepository.count() > 0) {
            log.info("[DataInit] 已有文档数据，跳过初始化");
            return;
        }

        log.info("[DataInit] 开始初始化测试文档...");

        initDocument(1L, "hr-handbook.txt", "employee-handbook.txt",
                "TXT", 1L, "test-docs/hr-handbook.txt");
        initDocument(2L, "tech-spec.txt", "tech-specification.txt",
                "TXT", 2L, "test-docs/tech-spec.txt");
        initDocument(3L, "product-faq.txt", "product-faq.txt",
                "TXT", 3L, "test-docs/product-faq.txt");
        initDocument(4L, "IMX6.pdf", "IMX6.pdf",
                "PDF", 4L, "test-docs/IMX6.pdf");

        log.info("[DataInit] 测试文档初始化完成，等待异步索引...");
    }

    private void initDocument(Long kbId, String minioPath, String fileName,
                               String fileType, Long uploadedBy,
                               String classpath) throws IOException {
        ClassPathResource resource = new ClassPathResource(classpath);
        byte[] content = resource.getInputStream().readAllBytes();

        KbDocument doc = new KbDocument();
        doc.setKbId(kbId);
        doc.setFileName(fileName);
        doc.setFileType(fileType);
        doc.setFileSize((long) content.length);
        doc.setMinioPath(minioPath);
        doc.setUploadedBy(uploadedBy);
        KbDocument saved = documentRepository.save(doc);

        // TXT/MD 本身就是文本，直接读；PDF/DOCX 是二进制，必须先走解析器
        String text;
        if ("PDF".equals(fileType) || "DOCX".equals(fileType)) {
            ParseResult parseResult = loaderService.load(
                    new ByteArrayInputStream(content), fileName);
            if (!parseResult.isSuccess()) {
                log.warn("[DataInit] 文档解析失败：{}，error={}", fileName, parseResult.getErrorMsg());
                return;
            }
            text = parseResult.getFullText();
            log.info("[DataInit] {} 解析完成，提取文本长度={}", fileName, text.length());
        } else {
            text = new String(content, StandardCharsets.UTF_8);
        }

        indexService.submitIndexTask(saved.getId(), text);

        log.info("[DataInit] 文档已提交索引：id={}, fileName={}", saved.getId(), fileName);
    }
}
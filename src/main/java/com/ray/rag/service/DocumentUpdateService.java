package com.ray.rag.service;

import com.ray.rag.entity.KbDocument;
import com.ray.rag.exception.BizException;
import com.ray.rag.repository.KbDocumentRepository;
import com.ray.rag.service.DocumentTxService.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@Service
@RequiredArgsConstructor
public class DocumentUpdateService {
    private final DocumentTxService tx;
    private final VisionService vision;
    private final PermissionService access;
    private final KbDocumentRepository docs;
    private final MinioStorageService storage;

    static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    public Submission stage(Long kb, Long id, MultipartFile file) {
        if (id == null) access.requireWrite(kb);
        else access.requireDocument(kb, id, true);
        String name = Objects.toString(file.getOriginalFilename(), "");
        if (name.isBlank() || name.length()>255 || name.contains("/") || name.contains("\\")
                || name.chars().anyMatch(Character::isISOControl) || name.lastIndexOf('.') <= 0
                || !Set.of("PDF","DOCX","MD","TXT","XLSX","PPTX","PNG","JPG","JPEG").contains(DocumentTxService.type(name))
                || file.isEmpty() || file.getSize() > 50L*1024*1024) {
            throw BizException.badRequest("请选择 50MB 以内的非空 PDF、DOCX、XLSX、PPTX、MD、TXT、PNG 或 JPEG 文件");
        }
        if (Set.of("JPEG","JPG","PNG").contains(DocumentTxService.type(name))) {
            if (!vision.ocrEnabled()) throw new BizException(409,"未开启 OCR");
            if (file.getSize()>5242880) throw BizException.badRequest("图片上限为 5 MB");
        }
        try {
            byte[] data = file.getBytes();
            String key = storage.store(kb, data);
            return tx.upload(kb, id, new Input(name, key, data.length, digest(data)));
        } catch (java.io.IOException e) { throw BizException.badRequest("读取上传文件失败"); }
    }

    private Long kbOf(Long id) {
        return docs.findById(id).orElseThrow(() -> BizException.notFound("文档不存在")).getKbId();
    }

    public KbDocument replaceDocument(Long id, MultipartFile file) {
        return stage(kbOf(id), id, file).document();
    }

    public void forceReindexAndSubmit(Long id) { tx.reuse(kbOf(id), id, null); }
    public void delete(Long id) { tx.delete(id); }
}

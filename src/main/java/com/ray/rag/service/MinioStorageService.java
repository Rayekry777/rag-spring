package com.ray.rag.service;

import io.minio.*;
import io.minio.errors.MinioException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class MinioStorageService {

    private final MinioClient minioClient;

    @Value("${minio.bucket}")
    private String bucket;

    /** 只写不可变对象，文件名独立存入数据库。 */
    public String store(Long kbId, byte[] bytes) {
        String path = "kb/" + kbId + "/" + UUID.randomUUID();
        try {
            ensureBucketExists();
            minioClient.putObject(PutObjectArgs.builder().bucket(bucket).object(path)
                    .stream(new ByteArrayInputStream(bytes), bytes.length, -1)
                    .contentType("application/octet-stream").build());
            return path;
        } catch (Exception e) {
            throw new com.ray.rag.exception.BizException(503, "原件存储暂不可用");
        }
    }

    public byte[] download(String objectPath) {
        try (InputStream stream = minioClient.getObject(GetObjectArgs.builder()
                .bucket(bucket).object(objectPath).build())) {
            return stream.readAllBytes();
        } catch (Exception e) {
            throw new com.ray.rag.exception.BizException(503, "暂时无法读取原件");
        }
    }

    /**
     * 删除 MinIO 中的文件（文档删除时调用）。
     */
    public void delete(String objectPath) {
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectPath)
                    .build());
            log.info("[MinIO] 删除成功：path={}", objectPath);
        } catch (Exception e) {
            // 删除失败不抛出异常，只记录警告（文件可能已经不存在）
            log.warn("[MinIO] 删除失败（可能已不存在）：path={}，error={}", objectPath, e.getMessage());
        }
    }

    private void ensureBucketExists() throws Exception {
        boolean exists = minioClient.bucketExists(BucketExistsArgs.builder()
                .bucket(bucket).build());
        if (!exists) {
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            log.info("[MinIO] Bucket 已创建：{}", bucket);
        }
    }
}
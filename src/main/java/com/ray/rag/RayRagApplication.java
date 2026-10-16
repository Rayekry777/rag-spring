package com.ray.rag;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync        // 开启异步，支持索引任务异步执行
@EnableRetry
@EnableCaching   // 开启 Spring Cache
public class RayRagApplication {
    public static void main(String[] args) {
        SpringApplication.run(RayRagApplication.class, args);
    }
}

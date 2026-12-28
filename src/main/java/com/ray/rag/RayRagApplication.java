package com.ray.rag;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.retry.annotation.EnableRetry;

@SpringBootApplication
@EnableRetry
public class RayRagApplication {
    public static void main(String[] args) {
        SpringApplication.run(RayRagApplication.class, args);
    }
}

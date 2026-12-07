package com.project5.backend;

import com.project5.backend.config.AwsProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** Spring Boot entrypoint for the Project 5 document ingestion and telemetry backend. */
@SpringBootApplication
@EnableConfigurationProperties(AwsProperties.class)
public class BackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(BackendApplication.class, args);
    }
}

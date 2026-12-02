package com.interviewreplay;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
@MapperScan("com.interviewreplay.mapper")
public class InterviewReplayApplication {
    public static void main(String[] args) {
        SpringApplication.run(InterviewReplayApplication.class, args);
    }
}

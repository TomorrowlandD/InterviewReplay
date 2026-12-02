package com.interviewreplay.pipeline;

import com.interviewreplay.config.AnalysisExecutorProperties;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class AnalysisExecutorConfig {

    public static final String ANALYSIS_TASK_EXECUTOR = "analysisTaskExecutor";

    @Bean(name = ANALYSIS_TASK_EXECUTOR)
    public ThreadPoolTaskExecutor analysisTaskExecutor(AnalysisExecutorProperties properties) {
        int corePoolSize = properties.getCorePoolSize() > 0 ? properties.getCorePoolSize() : 2;
        int maxPoolSize = properties.getMaxPoolSize() >= corePoolSize
                ? properties.getMaxPoolSize()
                : Math.max(corePoolSize, 4);
        int queueCapacity = properties.getQueueCapacity() >= 0 ? properties.getQueueCapacity() : 16;

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("analysis-pipeline-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        executor.initialize();
        return executor;
    }
}

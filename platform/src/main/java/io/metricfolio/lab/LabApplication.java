package io.metricfolio.lab;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableAsync
public class LabApplication {

    public static void main(String[] args) {
        SpringApplication.run(LabApplication.class, args);
    }

    /** 결과물 실행 등 일반 비동기 작업. */
    @Bean
    ThreadPoolTaskExecutor taskExecutor() {
        return executor("mf-task-", 4);
    }

    /**
     * 공통 검증은 한 번에 하나씩 실행한다. 모든 검증이 Maven·npm 캐시 볼륨을 공유하므로 동시 쓰기로 인한 손상·잠금 오류가
     * 특정 비교군의 빌드 실패로 기록되는 것을 막는다.
     */
    @Bean
    ThreadPoolTaskExecutor validationExecutor() {
        return executor("mf-validation-", 1);
    }

    private static ThreadPoolTaskExecutor executor(String prefix, int threads) {
        ThreadPoolTaskExecutor e = new ThreadPoolTaskExecutor();
        e.setThreadNamePrefix(prefix);
        e.setCorePoolSize(threads);
        e.setMaxPoolSize(threads);
        e.setQueueCapacity(Integer.MAX_VALUE);
        return e;
    }
}

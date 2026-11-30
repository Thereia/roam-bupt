package com.roambupt.web.config;

import com.roambupt.service.search.support.SearchIndexExecutorFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 异步装配：只给搜索索引用。
 *
 * <p>{@code @EnableAsync} 放在 web 层这一处，避免每个模块各开一次；线程池参数与拒绝策略
 * 都在 {@link SearchIndexExecutorFactory}（service 层），配置类只负责把你它注册成 bean。</p>
 */
@Configuration
@EnableAsync
public class SearchAsyncConfig {

    /** bean 名必须是 {@code searchIndexExecutor}，监听器的 {@code @Async} 按这个名字取。 */
    @Bean(name = SearchIndexExecutorFactory.BEAN_NAME)
    public ThreadPoolTaskExecutor searchIndexExecutor() {
        return SearchIndexExecutorFactory.create();
    }
}

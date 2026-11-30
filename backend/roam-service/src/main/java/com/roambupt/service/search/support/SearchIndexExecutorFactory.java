package com.roambupt.service.search.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 索引同步专用线程池的参数与拒绝策略。
 *
 * <p>索引是「尽力而为」：队列满了就丢，只告警，绝不把异常抛回请求线程；漏掉的文档由
 * {@code SearchIndexReconciler} 的对账补偿。不用 CallerRunsPolicy，是因为 AFTER_COMMIT 阶段调用方
 * 还是请求线程，回退执行等于把 embedding 外网调用又塞回用户请求。</p>
 *
 * <p>参数按「一台机器、发帖峰值几十 QPS」估：embedding 串行耗时约百毫秒，2 个核心线程够用，
 * 4 个最大线程应付突发，100 的队列能吃掉约 10 分钟的写入；再往上说明 ES/向量服务已经跟不上，
 * 这时候丢任务 + 对账比堆线程正确。</p>
 */
public final class SearchIndexExecutorFactory {

    public static final String BEAN_NAME = "searchIndexExecutor";

    static final int CORE_POOL_SIZE = 2;
    static final int MAX_POOL_SIZE = 4;
    static final int QUEUE_CAPACITY = 100;
    static final String THREAD_NAME_PREFIX = "search-index-";

    private static final Logger log = LoggerFactory.getLogger(SearchIndexExecutorFactory.class);

    private SearchIndexExecutorFactory() {
    }

    /** 由 web 层配置注册成 bean；Spring 负责 initialize / shutdown。 */
    public static ThreadPoolTaskExecutor create() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(CORE_POOL_SIZE);
        executor.setMaxPoolSize(MAX_POOL_SIZE);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setThreadNamePrefix(THREAD_NAME_PREFIX);
        executor.setRejectedExecutionHandler(droppingHandler());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }

    /** 拒绝即丢弃：记录任务数与池状态，不抛异常。 */
    public static RejectedExecutionHandler droppingHandler() {
        return (task, pool) -> log.warn(
                "search.index.rejected activeCount={} queueSize={} poolSize={}（索引任务丢弃，等对账补偿）",
                pool.getActiveCount(), pool.getQueue().size(), pool.getPoolSize());
    }
}

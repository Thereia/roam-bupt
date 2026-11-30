package com.roambupt.service.search;

import com.roambupt.service.search.support.SearchIndexExecutorFactory;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class SearchIndexExecutorTest {

    @Test
    void 线程池参数_固定为小核心加有界队列() {
        ThreadPoolTaskExecutor executor = SearchIndexExecutorFactory.create();
        executor.initialize();
        try {
            assertThat(executor.getCorePoolSize()).isEqualTo(2);
            assertThat(executor.getMaxPoolSize()).isEqualTo(4);
            assertThat(executor.getThreadNamePrefix()).isEqualTo("search-index-");
            assertThat(executor.getThreadPoolExecutor().getQueue().remainingCapacity()).isEqualTo(100);
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void 任务在专用线程上跑() throws Exception {
        ThreadPoolTaskExecutor executor = SearchIndexExecutorFactory.create();
        executor.initialize();
        try {
            AtomicReference<String> threadName = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            executor.execute(() -> {
                threadName.set(Thread.currentThread().getName());
                done.countDown();
            });

            assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(threadName.get()).startsWith("search-index-");
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void 队列满_拒绝时只告警不抛异常且任务被丢弃() throws Exception {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1), SearchIndexExecutorFactory.droppingHandler());
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean rejectedRan = new AtomicBoolean(false);
        try {
            pool.execute(() -> awaitQuietly(release));
            pool.execute(() -> { });

            // 满了以后再来一个：不能把异常抛回请求线程
            assertThatCode(() -> pool.execute(() -> rejectedRan.set(true)))
                    .doesNotThrowAnyException();
        } finally {
            release.countDown();
            pool.shutdown();
        }

        assertThat(pool.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
        assertThat(rejectedRan).isFalse();
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

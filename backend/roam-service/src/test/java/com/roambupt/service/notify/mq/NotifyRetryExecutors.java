package com.roambupt.service.notify.mq;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.mock;

/**
 * 测试用重试调度器：记录每次调度请求的延迟。
 *
 * <p>{@link #immediate()} 立即执行被调度的任务，让「重试 3 次后丢弃」在测试里同步收敛；
 * {@link #recording()} 只记录不执行，用来断言调用线程只是安排重试、没有自己跑去重发。</p>
 */
public final class NotifyRetryExecutors {

    private NotifyRetryExecutors() {
    }

    public static Recorder immediate() {
        return new Recorder(true);
    }

    public static Recorder recording() {
        return new Recorder(false);
    }

    /** 继承真实调度器只为拿到类型；{@link #schedule} 被替换，线程不会被真正用到。 */
    public static final class Recorder extends ScheduledThreadPoolExecutor {

        private final boolean runImmediately;
        private final List<Long> delaysMs = new ArrayList<>();
        private int scheduledCount;

        private Recorder(boolean runImmediately) {
            super(1);
            this.runImmediately = runImmediately;
        }

        @Override
        @SuppressWarnings("unchecked")
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            scheduledCount++;
            delaysMs.add(unit.toMillis(delay));
            if (runImmediately) {
                command.run();
            }
            return mock(ScheduledFuture.class);
        }

        public int scheduledCount() {
            return scheduledCount;
        }

        public List<Long> delaysMs() {
            return delaysMs;
        }
    }
}

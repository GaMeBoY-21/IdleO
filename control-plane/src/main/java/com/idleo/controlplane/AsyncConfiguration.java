package com.idleo.controlplane;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.task.SimpleAsyncTaskExecutorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.VirtualThreadTaskExecutor;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * What runs off the thread that asked for it. Never in an operator command. Each kind has an executor of its own, so one
 * can't hold another back:
 *
 * <ul>
 *   <li>{@link #APPLICATION}: a virtual thread each, as many as there are. A web request that answers later, and matching
 *       a session to a host (ADR 0015), which a renter is waiting for.
 *   <li>{@code taskExecutor}, what {@code @Async} and so every {@code @ApplicationModuleListener} uses: {@code
 *       events.listeners-at-once} at a time, the rest waiting their turn. A listener holds a database connection, and a
 *       batch of events starts one listener each: with no limit they took every connection there is, and the requests
 *       beside them timed out waiting for one.
 *   <li>{@link #NOTICES}: {@code events.notices-at-once}, for the listeners that send email, which is slow.
 * </ul>
 *
 * A listener still waiting when the instance stops isn't lost: its event is in the registry until it completes, and is
 * handed out again ({@link EventPublicationRetry}).
 *
 * <p>The executors are declared here, by the names Spring looks for, because the scheduler's thread pool
 * (SchedulingConfiguration) is an executor too: without this, Spring Boot steps its own aside and every async listener
 * queues behind the scheduled jobs on those few threads (SchedulingTests).
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
@Profile("!ops")
public class AsyncConfiguration {

    /** For {@code @Async}: what someone is waiting for now. */
    public static final String APPLICATION = "applicationTaskExecutor";

    /** For {@code @Async}: telling people things. */
    public static final String NOTICES = "noticesTaskExecutor";

    @Bean(name = APPLICATION)
    SimpleAsyncTaskExecutor applicationTaskExecutor(SimpleAsyncTaskExecutorBuilder builder) {
        return builder.build();
    }

    @Bean(name = "taskExecutor")
    ThreadPoolTaskExecutor listenersTaskExecutor(@Value("${events.listeners-at-once}") int atOnce) {
        return atMost(atOnce, "listener-");
    }

    @Bean(name = NOTICES)
    ThreadPoolTaskExecutor noticesTaskExecutor(@Value("${events.notices-at-once}") int atOnce) {
        return atMost(atOnce, "notice-");
    }

    private static ThreadPoolTaskExecutor atMost(int atOnce, String name) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadFactory(new VirtualThreadTaskExecutor(name).getVirtualThreadFactory());
        executor.setCorePoolSize(atOnce);
        executor.setMaxPoolSize(atOnce);
        return executor;
    }
}

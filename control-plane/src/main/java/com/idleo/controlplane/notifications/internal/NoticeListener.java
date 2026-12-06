package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AsyncConfiguration;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * A durable listener that tells someone something (ADR 0026): after the event's transaction commits, retried by Spring
 * Modulith's registry until it succeeds, like an {@code @ApplicationModuleListener}, with two differences. It takes its turn
 * on the notices' own executor, and it has no transaction around it: {@link Notifier} commits each step itself, so no
 * database connection is held while the mail server answers.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Async(AsyncConfiguration.NOTICES)
@TransactionalEventListener
@interface NoticeListener {}

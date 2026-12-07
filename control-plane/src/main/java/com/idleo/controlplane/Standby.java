package com.idleo.controlplane;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.beans.factory.annotation.Qualifier;

/**
 * The {@code JdbcClient} that reads the database's standby (ADR 0065), a moment behind the primary: for the admins' reports and
 * the control room's figures, which read much and decide nothing. Never for money about to move, nor for anything that must
 * see what was just written; and read-only, so a write through it fails.
 */
@Qualifier("standby")
@Target({ElementType.PARAMETER, ElementType.METHOD, ElementType.FIELD})
@Retention(RetentionPolicy.RUNTIME)
public @interface Standby {}

/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.support;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

/**
 * Runs code with a class's logger switched off, then puts its level back: the
 * way to check what a guarded log line ({@code if (logger.isWarnEnabled())})
 * does when the log is not wanted.
 */
public final class LogLevels {

    @FunctionalInterface
    public interface Action {
        void run() throws Exception;
    }

    private LogLevels() {
    }

    public static void silenced(Class<?> owner, Action action) throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(owner);
        Level before = logger.getLevel();
        logger.setLevel(Level.OFF);
        try {
            action.run();
        } finally {
            logger.setLevel(before);
        }
    }
}

package org.example.oms.support;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.AppenderBase;

/**
 * Captures what the command path logs (SPEC-0141): the entry points, the dispatcher, the processors,
 * the orchestrator, the tasks, the relay and the payload logger. Loggers are captured on every
 * thread, so a Kafka listener's lines are seen too; the MDC is copied when the event is logged.
 */
public final class CommandPathLog implements AutoCloseable {

    /** The logger the dispatcher writes a command's JSON to. */
    public static final String PAYLOAD = "oms.command.payload";

    /** The command path of the ticket's acceptance criteria. */
    static final List<String> LOGGERS = List.of(
            "org.example.oms.api.CommandController",
            "org.example.oms.api.GlobalExceptionHandler",
            "org.example.oms.config.CommandListener",
            "org.example.oms.service",
            "org.example.common.orchestration",
            PAYLOAD);

    /** One captured line. {@code throwable}: the class name of the exception logged with it, or null. */
    public record Line(Level level, String logger, String message, Map<String, String> mdc, String throwable,
            String thread) {

        public boolean isInfoOrAbove() {
            return level.isGreaterOrEqual(Level.INFO);
        }

        /** Whether the line is about one of these ids: in its MDC or in its text. */
        public boolean isAbout(String... ids) {
            return java.util.Arrays.stream(ids).anyMatch(id -> mdc.containsValue(id) || message.contains(id));
        }
    }

    private final List<Line> lines = Collections.synchronizedList(new ArrayList<>());
    private final Map<Logger, Level> levels = new LinkedHashMap<>();
    private final AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            IThrowableProxy thrown = event.getThrowableProxy();
            lines.add(new Line(event.getLevel(), event.getLoggerName(), event.getFormattedMessage(),
                    Map.copyOf(event.getMDCPropertyMap()), thrown != null ? thrown.getClassName() : null,
                    event.getThreadName()));
        }
    };

    /** Starts capturing at the levels in force. */
    public CommandPathLog start() {
        appender.setContext((ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory());
        appender.start();
        for (String name : LOGGERS) {
            Logger logger = logger(name);
            levels.put(logger, logger.getLevel());
            logger.addAppender(appender);
        }
        return this;
    }

    /** Sets one command-path logger's level until {@link #stop()}. */
    public CommandPathLog level(String name, Level level) {
        logger(name).setLevel(level);
        return this;
    }

    /** Sets every command-path logger but the payload logger to DEBUG until {@link #stop()}. */
    public CommandPathLog debug() {
        LOGGERS.stream().filter(name -> !name.equals(PAYLOAD)).forEach(name -> level(name, Level.DEBUG));
        return this;
    }

    /** Stops capturing and puts the levels back. */
    public void stop() {
        levels.forEach((logger, level) -> {
            logger.detachAppender(appender);
            logger.setLevel(level);
        });
        levels.clear();
        appender.stop();
    }

    @Override
    public void close() {
        stop();
    }

    public void clear() {
        lines.clear();
    }

    /** Everything captured so far, in order. */
    public List<Line> lines() {
        synchronized (lines) {
            return List.copyOf(lines);
        }
    }

    /** The captured lines at INFO or above. */
    public List<Line> infoAndAbove() {
        return lines().stream().filter(Line::isInfoOrAbove).toList();
    }

    private static Logger logger(String name) {
        return (Logger) LoggerFactory.getLogger(name);
    }
}

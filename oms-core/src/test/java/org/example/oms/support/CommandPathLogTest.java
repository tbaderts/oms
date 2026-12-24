package org.example.oms.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import ch.qos.logback.classic.Level;

/** SPEC-0141: the helper the command-path log tests count lines with. */
class CommandPathLogTest {

    @Test
    void capturesLevelMessageMdcAndThrowable() {
        var tasks = LoggerFactory.getLogger("org.example.oms.service.command.tasks.SomeTask");
        CommandPathLog log = new CommandPathLog().start();
        try {
            MDC.put("orderId", "ORD-1");
            tasks.warn("refused {}", "it", new IllegalStateException("boom"));
            MDC.remove("orderId");
            LoggerFactory.getLogger("org.example.oms.other").warn("not on the command path");

            assertThat(log.lines()).containsExactly(new CommandPathLog.Line(Level.WARN,
                    "org.example.oms.service.command.tasks.SomeTask", "refused it",
                    Map.of("orderId", "ORD-1"), IllegalStateException.class.getName(), Thread.currentThread().getName()));
            assertThat(log.lines().getFirst().isAbout("ORD-1")).isTrue();
            assertThat(log.lines().getFirst().isAbout("ORD-2")).isFalse();

            log.clear();
            assertThat(log.lines()).isEmpty();

            log.debug();
            tasks.debug("step");
            assertThat(log.lines()).hasSize(1);
            assertThat(log.infoAndAbove()).isEmpty();
        } finally {
            MDC.remove("orderId");
            log.stop();
        }

        tasks.warn("after stop");
        assertThat(log.lines()).as("nothing captured after stop").hasSize(1);
        assertThat(tasks.isDebugEnabled()).as("the level is put back").isFalse();
    }
}

package org.example.oms.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.example.oms.support.CommandPathLog;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import ch.qos.logback.classic.Level;
import jakarta.servlet.http.HttpServletRequest;

/** SPEC-0141: the handler is silent about a fault only when the dispatcher has logged it. */
class GlobalExceptionHandlerTest {

    @RestController
    static class Failing {
        @GetMapping("/query")
        String query() {
            throw new IllegalStateException("a bug outside a dispatch");
        }

        @GetMapping("/dispatched")
        String dispatched(HttpServletRequest request) {
            request.setAttribute(CommandController.COMMAND_LOGGED, true);
            throw new IllegalStateException("a bug in a dispatch");
        }
    }

    @Test
    void anErrorOutsideADispatchIsStillLoggedAtError() throws Exception {
        List<CommandPathLog.Line> lines = linesOf("/query");

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().level()).isEqualTo(Level.ERROR);
        assertThat(lines.getFirst().message()).isEqualTo("Unexpected error");
        assertThat(lines.getFirst().throwable()).isEqualTo(IllegalStateException.class.getName());
    }

    @Test
    void anErrorTheDispatcherLoggedIsNotLoggedAgain() throws Exception {
        assertThat(linesOf("/dispatched")).isEmpty();
    }

    /** The lines at INFO or above while the request, answered 500, is handled. */
    private static List<CommandPathLog.Line> linesOf(String path) throws Exception {
        try (CommandPathLog log = new CommandPathLog().start()) {
            MockMvcBuilders.standaloneSetup(new Failing()).setControllerAdvice(new GlobalExceptionHandler()).build()
                    .perform(get(path)).andExpect(status().isInternalServerError());
            return log.infoAndAbove();
        }
    }
}

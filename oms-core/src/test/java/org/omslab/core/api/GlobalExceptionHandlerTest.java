package org.omslab.core.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.omslab.core.service.ConflictingRepeatException;
import org.omslab.core.service.DuplicateCommandException;
import org.omslab.core.service.RepeatConflict;
import org.omslab.core.service.command.KeyHeldException;
import org.omslab.core.service.command.RecordPosition;
import org.omslab.core.support.CommandPathLog;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.ServletWebRequest;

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

    /** SPEC-0145 AC-5: the detail says which fill was applied before; everything else is as for a repeated commandId. */
    @Test
    void aRepeatedFillIsADuplicateCommandProblem() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ServletWebRequest request = new ServletWebRequest(new MockHttpServletRequest());

        ProblemDetail fill = handler.handleDuplicateCommand(
                new DuplicateCommandException("ORD-1", null, "Execution E-1 was already applied to order ORD-1"), request);
        assertThat(fill.getStatus()).isEqualTo(409);
        assertThat(fill.getType()).hasToString("urn:oms:error:duplicate-command");
        assertThat(fill.getTitle()).isEqualTo("Duplicate Command");
        assertThat(fill.getDetail()).isEqualTo("Execution E-1 was already applied to order ORD-1");
        assertThat(fill.getProperties()).containsEntry("orderId", "ORD-1").doesNotContainKey("commandId");

        ProblemDetail command = handler.handleDuplicateCommand(new DuplicateCommandException("ORD-1", "C-1"), request);
        assertThat(command.getStatus()).isEqualTo(409);
        assertThat(command.getType()).isEqualTo(fill.getType());
        assertThat(command.getDetail()).isEqualTo("Command C-1 was already applied to order ORD-1");
        assertThat(command.getProperties()).containsEntry("orderId", "ORD-1").containsEntry("commandId", "C-1");
    }

    /** SPEC-0205 AC-7: the problem names the order and the repeated id, by its own field. */
    @Test
    void aConflictingRepeatIsItsOwnProblem() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ServletWebRequest request = new ServletWebRequest(new MockHttpServletRequest());

        ProblemDetail fill = handler.handleConflictingRepeat(new ConflictingRepeatException(
                "ORD-1", RepeatConflict.ofContent(RepeatConflict.EXEC_ID, "E-1", "ORD-1", "lastQty 50 -> 60")), request);
        assertThat(fill.getStatus()).isEqualTo(409);
        assertThat(fill.getType()).hasToString("urn:oms:error:conflicting-repeat");
        assertThat(fill.getTitle()).isEqualTo("Conflicting Repeat");
        assertThat(fill.getDetail()).isEqualTo("execId E-1 was already applied to order ORD-1 with other content: lastQty 50 -> 60");
        assertThat(fill.getProperties()).containsEntry("orderId", "ORD-1").containsEntry("execId", "E-1")
                .containsKey("timestamp").doesNotContainKey("commandId");

        ProblemDetail command = handler.handleConflictingRepeat(
                new ConflictingRepeatException("ORD-2", RepeatConflict.onAnotherOrder("C-1", "ORD-1")), request);
        assertThat(command.getDetail()).isEqualTo("commandId C-1 was already used by another command on order ORD-1");
        assertThat(command.getProperties()).containsEntry("orderId", "ORD-2").containsEntry("commandId", "C-1")
                .doesNotContainKey("execId");
    }

    /** The lines at INFO or above while the request, answered 500, is handled. */
    private static List<CommandPathLog.Line> linesOf(String path) throws Exception {
        try (CommandPathLog log = new CommandPathLog().start()) {
            MockMvcBuilders.standaloneSetup(new Failing()).setControllerAdvice(new GlobalExceptionHandler()).build()
                    .perform(get(path)).andExpect(status().isInternalServerError());
            return log.infoAndAbove();
        }
    }

    /** SPEC-0149 AC-6 */
    @Test
    void aHeldKeyIsAConflict() {
        ProblemDetail held = new GlobalExceptionHandler().handleKeyHeld(
                new KeyHeldException("ORD-1", new RecordPosition("commands", 2, 7L)));

        assertThat(held.getStatus()).isEqualTo(409);
        assertThat(held.getType()).hasToString("urn:oms:error:key-held");
        assertThat(held.getTitle()).isEqualTo("Order Held");
        assertThat(held.getDetail()).isEqualTo("Order ORD-1 is held behind a dead-lettered command (commands/2/7)");
        assertThat(held.getProperties()).containsEntry("orderId", "ORD-1").containsEntry("heldBehind", "commands/2/7")
                .doesNotContainKey("retryable");
    }
}

package org.omslab.core.api;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.omslab.common.state.StateTransitionException;
import org.omslab.core.service.command.KeyHeldException;
import org.slf4j.event.Level;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    /** Whether the exception came out of a command's dispatch, which has logged it (SPEC-0141). */
    private static boolean dispatchLogged(WebRequest request) {
        return request.getAttribute(CommandController.COMMAND_LOGGED, RequestAttributes.SCOPE_REQUEST) != null;
    }

    /** The level given, or DEBUG when the command's one line is written already. */
    private static Level levelOf(Level level, WebRequest request) {
        return dispatchLogged(request) ? Level.DEBUG : level;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex, WebRequest request) {
        log.atLevel(levelOf(Level.WARN, request)).log("Bad request: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:bad-request"));
        problem.setTitle("Bad Request");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /** An outbox message or dead-letter topic that is not there (SPEC-0075). */
    @ExceptionHandler(org.omslab.core.admin.AdminNotFoundException.class)
    public ProblemDetail handleNotFound(org.omslab.core.admin.AdminNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:not-found"));
        problem.setTitle("Not Found");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /** An outbox message an operator asked to redrive that is not parked (SPEC-0099). */
    @ExceptionHandler(org.omslab.core.admin.OutboxNotParkedException.class)
    public ProblemDetail handleNotParked(org.omslab.core.admin.OutboxNotParkedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:not-parked"));
        problem.setTitle("Not Parked");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /** A dead letter that can never be redriven: another topic, or no command-topic origin (SPEC-0099). */
    @ExceptionHandler(org.omslab.core.admin.NotRedrivableException.class)
    public ProblemDetail handleNotRedrivable(org.omslab.core.admin.NotRedrivableException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:not-redrivable"));
        problem.setTitle("Not Redrivable");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /** A placement the OMS refused (SPEC-0022): its status, type and reason. */
    @ExceptionHandler(CommandRefusedException.class)
    public ProblemDetail handleCommandRefused(CommandRefusedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        problem.setType(ex.getType());
        problem.setTitle(ex.getStatus() == HttpStatus.NOT_FOUND ? "Not Found" : "Command Refused");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * The caller's roles do not allow this (SPEC-0098): a command type ({@link CommandForbiddenException}),
     * or an Admin operation or a non-health actuator endpoint without {@code oms-ops}, which the
     * filter chain's access-denied handler forwards here. Logs nothing: the refusal's WARN line was
     * written where it was decided.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleForbidden(AccessDeniedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:forbidden"));
        problem.setTitle("Forbidden");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /** No order with the orderId a query asked for (SPEC-0021). */
    @ExceptionHandler(org.omslab.core.service.OrderNotFoundException.class)
    public ProblemDetail handleOrderNotFound(org.omslab.core.service.OrderNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:not-found"));
        problem.setTitle("Not Found");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /** Dead letters cannot be read or a redrive written now: Kafka unreachable, too slow or disabled (SPEC-0075, SPEC-0099). */
    @ExceptionHandler(org.omslab.core.admin.DeadLetterUnavailableException.class)
    public ProblemDetail handleDeadLetterUnavailable(org.omslab.core.admin.DeadLetterUnavailableException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:kafka-unavailable"));
        problem.setTitle("Kafka Unavailable");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * A stored event of a newer schema version than this build reads (SPEC-0111). The request is valid
     * but this build cannot serve it, and retrying on it will not help; the detail names both versions.
     */
    @ExceptionHandler(org.omslab.core.service.eventlog.UnsupportedEventSchemaVersionException.class)
    public ProblemDetail handleUnsupportedEventSchemaVersion(
            org.omslab.core.service.eventlog.UnsupportedEventSchemaVersionException ex) {
        log.error("Unsupported event schema version: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:unsupported-event-schema-version"));
        problem.setTitle("Unsupported Event Schema Version");
        problem.setProperty("storedVersion", ex.storedVersion());
        problem.setProperty("currentVersion", ex.currentVersion());
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * Request bodies that break the contract (a required field missing, a string too short). The
     * format is the one in framework/exception-handling.md: every failing field, keyed by its path
     * (e.g. {@code order.sessionId}), so the caller can see what to fix. Spring's default body only
     * said "Invalid request content."
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        Map<String, List<String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.groupingBy(
                        FieldError::getField,
                        TreeMap::new,
                        Collectors.mapping(FieldError::getDefaultMessage, Collectors.toList())));
        log.warn("Validation failed for fields: {}", errors.keySet());

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Validation failed for one or more fields");
        problem.setType(URI.create("urn:oms:error:validation-failed"));
        problem.setTitle("Validation Failed");
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("errorCode", "OMS-VAL-002");
        problem.setProperty("errors", errors);
        return handleExceptionInternal(ex, problem, headers, HttpStatus.BAD_REQUEST, request);
    }

    /**
     * Query and path parameters that break the contract (e.g. {@code limit} outside 1..5000). The
     * generated API interfaces are {@code @Validated}, so these arrive as constraint violations
     * rather than binding errors; they get the same validation-failed body as request bodies, keyed
     * by parameter name.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex) {
        Map<String, List<String>> errors = ex.getConstraintViolations().stream()
                .collect(Collectors.groupingBy(
                        GlobalExceptionHandler::parameterName,
                        TreeMap::new,
                        Collectors.mapping(ConstraintViolation::getMessage, Collectors.toList())));
        log.warn("Validation failed for parameters: {}", errors.keySet());

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Validation failed for one or more fields");
        problem.setType(URI.create("urn:oms:error:validation-failed"));
        problem.setTitle("Validation Failed");
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("errorCode", "OMS-VAL-002");
        problem.setProperty("errors", errors);
        return problem;
    }

    /**
     * "searchExecutions.size" → "size": the method name means nothing to the caller. Only that first
     * segment goes, so a nested path keeps its context ("execute.cmd.order.price" → "cmd.order.price").
     */
    private static String parameterName(ConstraintViolation<?> violation) {
        String path = violation.getPropertyPath().toString();
        return path.substring(path.indexOf('.') + 1);
    }

    @ExceptionHandler(StateTransitionException.class)
    public ProblemDetail handleStateTransition(StateTransitionException ex, WebRequest request) {
        log.atLevel(levelOf(Level.WARN, request)).log("Invalid state transition: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:invalid-state-transition"));
        problem.setTitle("Invalid State Transition");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * A command the order already applied, by its commandId (SPEC-0046) or, for a fill, by its execId
     * (SPEC-0145): it changed nothing, and retrying it never will. One answer on every path,
     * whether the dedup lookup or the unique constraint caught it.
     */
    @ExceptionHandler(org.omslab.core.service.DuplicateCommandException.class)
    public ProblemDetail handleDuplicateCommand(org.omslab.core.service.DuplicateCommandException ex, WebRequest request) {
        log.atLevel(levelOf(Level.WARN, request)).log("Duplicate command: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                ex.getDetail() != null
                        ? ex.getDetail()
                        : "Command " + ex.getCommandId() + " was already applied to order " + ex.getOrderId());
        problem.setType(URI.create("urn:oms:error:duplicate-command"));
        problem.setTitle("Duplicate Command");
        problem.setProperty("orderId", ex.getOrderId());
        if (ex.getCommandId() != null) {
            problem.setProperty("commandId", ex.getCommandId());
        }
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * A command that reuses an id of the order with other content (SPEC-0205). A type of its own, so that
     * the sender does not take it for a command that was applied. The repeated id is named by its field.
     */
    @ExceptionHandler(org.omslab.core.service.ConflictingRepeatException.class)
    public ProblemDetail handleConflictingRepeat(
            org.omslab.core.service.ConflictingRepeatException ex, WebRequest request) {
        log.atLevel(levelOf(Level.WARN, request)).log("Conflicting repeat: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:conflicting-repeat"));
        problem.setTitle("Conflicting Repeat");
        problem.setProperty("orderId", ex.getOrderId());
        problem.setProperty(ex.getConflict().idName(), ex.getConflict().id());
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * A unique-constraint violation here means a duplicate command, not a server fault — most often
     * a redelivered order with a clOrdId already seen on the session. Previously this escaped as a
     * 500 "An unexpected error occurred", which told the caller nothing actionable.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex, WebRequest request) {
        log.atLevel(levelOf(Level.WARN, request)).log("Constraint violation: {}", ex.getMostSpecificCause().getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "The request conflicts with existing data. This is usually a duplicate command "
                        + "that has already been applied.");
        problem.setType(URI.create("urn:oms:error:conflict"));
        problem.setTitle("Conflict");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * An earlier command of the order's tree is a dead letter (SPEC-0149). Not marked retryable: it
     * clears when an operator has redriven that one. The dispatcher logged it.
     */
    @ExceptionHandler(KeyHeldException.class)
    public ProblemDetail handleKeyHeld(KeyHeldException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(URI.create("urn:oms:error:key-held"));
        problem.setTitle("Order Held");
        problem.setProperty("orderId", ex.getOrderId());
        problem.setProperty("heldBehind", ex.getHeldBehind().toString());
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * Two commands changed the same order concurrently and one lost: an optimistic conflict on the
     * order's version, or a lock failure or deadlock between them (SPEC-0027). The command is safe
     * to retry — say so, rather than reporting an internal error.
     */
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ProblemDetail handleOptimisticLocking(ConcurrencyFailureException ex, WebRequest request) {
        log.atLevel(levelOf(Level.WARN, request)).log("Concurrent modification: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "The order was modified concurrently. Retry the command.");
        problem.setType(URI.create("urn:oms:error:concurrent-modification"));
        problem.setTitle("Concurrent Modification");
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("retryable", true);
        return problem;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGeneric(Exception ex, WebRequest request) {
        if (dispatchLogged(request)) {
            log.debug("Unexpected error: {}", ex.toString());
        } else {
            log.error("Unexpected error", ex);
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred");
        problem.setType(URI.create("urn:oms:error:internal"));
        problem.setTitle("Internal Server Error");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}

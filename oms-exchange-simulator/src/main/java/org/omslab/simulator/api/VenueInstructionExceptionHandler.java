package org.omslab.simulator.api;

import java.net.URI;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import lombok.extern.slf4j.Slf4j;

/** Errors of the control API as Problem+JSON, in the format oms-core uses (framework/exception-handling.md). */
@RestControllerAdvice(assignableTypes = VenueInstructionController.class)
@Slf4j
class VenueInstructionExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidField(MethodArgumentNotValidException e) {
        ProblemDetail problem =
                problem(HttpStatus.BAD_REQUEST, "validation-failed", "Validation Failed", "Validation failed for one or more fields");
        Map<String, String> errors = e.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.toMap(FieldError::getField, FieldError::getDefaultMessage, (a, b) -> a + "; " + b));
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "bad-request", "Bad Request", "The body is not a readable instruction");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail impossible(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, "bad-request", "Bad Request", e.getMessage());
    }

    @ExceptionHandler(OrderAlreadyReceivedException.class)
    ProblemDetail alreadyReceived(OrderAlreadyReceivedException e) {
        return problem(HttpStatus.CONFLICT, "order-already-received", "Order Already Received", e.getMessage());
    }

    /** The engine did not get to the call in time; the instruction is not kept. */
    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail engineBusy(IllegalStateException e) {
        log.error("The control API got no answer from the engine", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal", "Internal Error", "The venue did not answer in time");
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:oms:error:" + type));
        problem.setTitle(title);
        return problem;
    }
}

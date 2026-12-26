package org.example.oms.service.command;

import java.util.Optional;
import java.util.stream.Collectors;

import org.example.common.model.cmd.Command;
import org.springframework.stereotype.Component;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

/**
 * Finds the strings of a command that are longer than the command API's contract allows (SPEC-0150).
 *
 * <p>The limits are the {@code maxLength} of {@code oms-cmd-api.yml}, which the generated models carry
 * as {@link Size}. REST checks them with every other constraint when it binds the body. A Kafka command
 * comes as Avro, which cannot state a length, and is checked here, for its lengths only: the other
 * constraints of the REST contract, such as required fields, have never applied to it.
 *
 * <p>One string is left out: the {@code text} of a lifecycle command, the free text with which the venue
 * explains a reject or a cancel. It is cut where it is stored, so it cannot fail in the database, and an
 * order must not be held up by a long explanation. A create's text is {@code order.text} and is checked.
 */
@Component
@RequiredArgsConstructor
public class CommandStringLimits {

    /** The path of a lifecycle command's free text. */
    private static final String FREE_TEXT = "text";

    private final Validator validator;

    /**
     * The over-long strings of the command, as {@code path: message} joined by {@code "; "}; empty when
     * there is none. Path and message are those REST answers with. The value itself is not quoted.
     */
    public Optional<String> violations(Command command) {
        String tooLong = validator.validate(command).stream()
                .filter(CommandStringLimits::isTooLong)
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        return tooLong.isEmpty() ? Optional.empty() : Optional.of(tooLong);
    }

    private static boolean isTooLong(ConstraintViolation<Command> violation) {
        return violation.getConstraintDescriptor().getAnnotation() instanceof Size size
                && violation.getInvalidValue() instanceof String value
                && value.length() > size.max()
                && !FREE_TEXT.equals(violation.getPropertyPath().toString());
    }
}

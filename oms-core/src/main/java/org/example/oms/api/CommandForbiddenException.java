package org.example.oms.api;

import org.springframework.security.access.AccessDeniedException;

/**
 * A command whose type the caller's roles do not allow over the command API (SPEC-0098). Answered
 * 403 with the problem type {@code urn:oms:error:forbidden} by {@link GlobalExceptionHandler}; the
 * command was never dispatched, so nothing was applied; the command log has a FORBIDDEN row (SPEC-0146).
 */
public class CommandForbiddenException extends AccessDeniedException {

    private final String commandType;

    public CommandForbiddenException(String commandType, String detail) {
        super(detail);
        this.commandType = commandType;
    }

    /** The refused command's type, as in the API discriminator. */
    public String getCommandType() {
        return commandType;
    }
}

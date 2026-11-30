package org.example.oms.api;

import java.net.URI;

import org.springframework.http.HttpStatus;

/**
 * A command the OMS refused, answered as an RFC 7807 problem detail (SPEC-0022, design D14). Raised by
 * {@link CommandController} after the dispatcher has logged the refusal and rolled the command back,
 * for placements: their refusals carry a reason the caller acts on (the unplaced quantity, the client
 * order's state), and an unknown client order is 404. The other commands keep their CommandResult.
 */
public class CommandRefusedException extends RuntimeException {

    private final HttpStatus status;
    private final URI type;

    public CommandRefusedException(HttpStatus status, URI type, String detail) {
        super(detail);
        this.status = status;
        this.type = type;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public URI getType() {
        return type;
    }
}

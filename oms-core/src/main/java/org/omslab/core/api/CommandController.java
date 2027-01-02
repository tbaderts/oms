package org.omslab.core.api;

import java.net.URI;
import java.time.Instant;

import org.omslab.common.api.ExecuteApi;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.CommandResult;
import org.omslab.common.model.cmd.CommandStatus;
import org.omslab.core.service.ConflictingRepeatException;
import org.omslab.core.service.DuplicateCommandException;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.omslab.core.security.CommandAuthorizer;
import org.omslab.core.service.command.CommandRegistry;
import org.omslab.core.service.commandlog.CommandLogWriter;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * The command API. Commands are dispatched (and logged) by {@link CommandDispatcher}; this only maps
 * the outcome to an HTTP answer (SPEC-0046):
 *
 * <ul>
 *   <li>a type the caller's roles do not allow: 403 {@code urn:oms:error:forbidden}, before dispatch,
 *       so nothing is applied; the command log has a FORBIDDEN row ({@link CommandAuthorizer}, SPEC-0098, SPEC-0146). An invalid body is a
 *       400 first, from validation; so is a command other than a create without a commandId (SPEC-0145);
 *   <li>applied: 201 when it created an order or an execution, 200 otherwise;
 *   <li>refused: 400 (a problem detail when the type's registry entry names a problem type), 404
 *       for a placement on an unknown order, or 409 {@code urn:oms:error:duplicate-command} when the order already applied
 *       the command's commandId or the fill it reports (SPEC-0145), or 409 {@code urn:oms:error:conflicting-repeat} when that id
 *       came with other content (SPEC-0205);
 *   <li>unsupported type: 501 (defensive: a type without a registry entry is already refused with 403);
 *   <li>an exception: whatever {@link GlobalExceptionHandler} makes of it (409 for a concurrent
 *       modification, 400 for a bad argument, 500 otherwise).
 * </ul>
 */
@RequiredArgsConstructor
@RestController
@Profile("!query") // the read-only query service has no command or operations endpoints (SPEC-0021)
@RequestMapping("/api/command")
public class CommandController implements ExecuteApi {

    /** Request attribute: the dispatcher has logged what became of the request's command (SPEC-0141). */
    static final String COMMAND_LOGGED = "oms.command.logged";

    private final CommandDispatcher commandDispatcher;
    private final CommandRegistry commandRegistry;
    private final CommandAuthorizer commandAuthorizer;
    private final CommandLogWriter commandLog;

    /** Runs with bean validation on the request body, so a missing commandId is one more field error. */
    @InitBinder
    void commandRules(WebDataBinder binder) {
        if (binder.getTarget() instanceof Command) {
            binder.addValidators(new CommandIdRequiredValidator());
        }
    }

    @Override
    @Operation(
            summary = "Execute a command",
            requestBody =
                    @RequestBody(
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            examples = {
                                                @ExampleObject(
                                                        name = "OrderCreateCmd",
                                                        summary = "Order create command",
                                                        value =
                                                                "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"orderId\":null,\"parentOrderId\":null,\"rootOrderId\":null,\"sessionId\":\"test-session\",\"clOrdId\":\"20250621-test-001\",\"sendingTime\":null,\"account\":\"test-account\",\"origClOrdId\":null,\"execInst\":\"NO_CROSS\",\"handlInst\":\"AUTO\",\"securityIdSource\":\"ISIN\",\"orderQty\":100.00,\"cashOrderQty\":null,\"positionEffect\":null,\"securityDesc\":\"desc\",\"securityType\":null,\"maturityMonthYear\":null,\"strikePrice\":null,\"priceType\":\"PER_UNIT\",\"putOrCall\":null,\"underlyingSecurityType\":null,\"ordType\":\"LIMIT\",\"price\":172.06,\"stopPx\":null,\"securityId\":\"US0378331005\",\"side\":\"BUY\",\"symbol\":\"AAPL\",\"timeInForce\":\"DAY\",\"exDestination\":\"XNAS\",\"settlCurrency\":\"USD\",\"expireTime\":null,\"securityExchange\":\"XNAS\",\"text\":\"Test"
                                                                        + " order\"}}"),
                                                @ExampleObject(
                                                        name = "OrderAcceptCmd",
                                                        summary = "Order accept command",
                                                        value =
                                                                "{\"type\":\"OrderAcceptCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"accept-12345-1\",\"orderId\":\"12345\"}"),
                                                @ExampleObject(
                                                        name = "OrderCancelRequestCmd",
                                                        summary = "Request cancellation of the open quantity",
                                                        value =
                                                                "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"cancel-12345-1\",\"orderId\":\"12345\"}")
                                            })))
    public ResponseEntity<CommandResult> executeCommand(@Valid Command command) {
        // The SLA clock starts here, at the earliest point in the request we control. Taking it
        // inside a processor would silently exclude whatever the dispatch below costs.
        Instant receivedTime = Instant.now();
        CommandOrigin origin = CommandOrigin.rest(RestPrincipal.current(), receivedTime);
        // Authorization by command type (SPEC-0098): a refused command is logged (SPEC-0146), never dispatched.
        try {
            commandAuthorizer.authorize(command, SecurityContextHolder.getContext().getAuthentication());
        } catch (CommandForbiddenException e) {
            commandLog.forbidden(command, origin, commandRegistry.orderIdOf(command), e.getMessage());
            throw e;
        }

        return switch (dispatch(command, origin)) {
            case CommandDispatch.Applied applied -> ResponseEntity
                    .status(applied.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    // The version the command produced, for read-your-writes (SPEC-0050).
                    .body(result(applied.resultId(), CommandStatus.OK, applied.message()).orderVersion(applied.orderVersion()));
            // It reuses an id of the order with other content, so it was not applied (SPEC-0205).
            case CommandDispatch.Refused refused when refused.conflict() != null -> {
                markLogged();
                throw new ConflictingRepeatException(refused.orderId(), refused.conflict());
            }
            // The order already applied it: by its commandId, or the fill by its execId (SPEC-0145).
            case CommandDispatch.Refused refused when refused.isRepeat() -> {
                markLogged();
                throw new DuplicateCommandException(
                        refused.orderId(), refused.commandId(), refused.alreadyApplied() ? refused.reason() : null);
            }
            // A placement's refusal is a problem detail (SPEC-0022, design D14): 404 when the client
            // order does not exist, 400 with the reason otherwise.
            case CommandDispatch.Refused refused when refused.notFound() -> {
                throw new CommandRefusedException(
                        HttpStatus.NOT_FOUND, URI.create("urn:oms:error:not-found"), refused.reason());
            }
            // A placement's or an execution lifecycle command's refusal is a problem detail too
            // (SPEC-0022 D14, SPEC-0030 D9): its type's registry entry names the problem type (SPEC-0106).
            case CommandDispatch.Refused refused when commandRegistry.refusalProblemType(command).isPresent() -> {
                throw new CommandRefusedException(
                        HttpStatus.BAD_REQUEST, commandRegistry.refusalProblemType(command).get(), refused.reason());
            }
            case CommandDispatch.Refused refused -> {
                yield ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(result(refused.orderId(), CommandStatus.FAILED, refused.message()));
            }
            case CommandDispatch.Unsupported unsupported -> ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED)
                    .body(result(null, CommandStatus.FAILED, "Command type not yet implemented"));
        };
    }

    /** Dispatches the command. An exception that leaves the dispatcher has been logged there (SPEC-0141). */
    private CommandDispatch dispatch(Command command, CommandOrigin origin) {
        try {
            return commandDispatcher.dispatch(command, origin);
        } catch (RuntimeException e) {
            markLogged();
            throw e;
        }
    }

    /** Tells {@link GlobalExceptionHandler} that this request's outcome has its line already. */
    private static void markLogged() {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null) {
            request.setAttribute(COMMAND_LOGGED, true, RequestAttributes.SCOPE_REQUEST);
        }
    }

    private static CommandResult result(String id, CommandStatus status, String message) {
        return CommandResult.builder().id(id != null ? id : "").status(status).message(message).build();
    }
}

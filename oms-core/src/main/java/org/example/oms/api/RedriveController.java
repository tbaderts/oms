package org.example.oms.api;

import org.example.common.api.RedriveApi;
import org.example.common.model.cmd.CommandRedriveResult;
import org.example.common.model.cmd.OutboxRedriveResult;
import org.example.oms.admin.CommandRedriveService;
import org.example.oms.admin.OutboxRedriveService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * The operator's redrive actions (SPEC-0099, tag Redrive of {@code oms-cmd-api.yml}): release a
 * parked outbox message, or write a dead-lettered command back to the command topic. Needs the role
 * {@code oms-ops} ({@code SecurityConfig.ADMIN_PATHS}). The caller is the token's principal, passed
 * down for the audit line. Refusals are problem details ({@link GlobalExceptionHandler}): 404
 * not-found, 409 not-parked, 422 not-redrivable, 503 kafka-unavailable.
 */
@RestController
@Profile("!query") // the read-only query service has no command or operations endpoints (SPEC-0021)
@RequestMapping("/api/command")
@RequiredArgsConstructor
public class RedriveController implements RedriveApi {

    private final OutboxRedriveService outboxRedriveService;
    private final CommandRedriveService commandRedriveService;

    @Override
    public ResponseEntity<OutboxRedriveResult> redriveOutboxMessage(Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(outboxRedriveService.redrive(id, RestPrincipal.current()));
    }

    @Override
    public ResponseEntity<CommandRedriveResult> redriveDeadLetterCommand(String topic, Integer partition, Long offset) {
        return ResponseEntity.ok(commandRedriveService.redrive(topic, partition, offset, RestPrincipal.current()));
    }
}

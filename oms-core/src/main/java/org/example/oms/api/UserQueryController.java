package org.example.oms.api;

import org.example.common.api.MeApi;
import org.example.common.model.query.UserEntitlementsDto;
import org.example.oms.security.CommandAuthorizer;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * {@code /me} of the query API (SPEC-0130): what the signed-in caller may do, derived from the rules
 * oms-core enforces, so a client offers only that and keeps no copy of the rules. The command types
 * are those {@link CommandAuthorizer} lets through for the caller; admin access is the role the
 * Admin paths require. No profile: the read-only query service serves it too.
 */
@RestController
@RequestMapping("/api/query")
@RequiredArgsConstructor
public class UserQueryController implements MeApi {

    private final CommandAuthorizer commandAuthorizer;

    @Override
    public ResponseEntity<UserEntitlementsDto> getMe() {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        return ResponseEntity.ok(new UserEntitlementsDto(
                caller != null ? caller.getName() : null,
                commandAuthorizer.allowedTypes(caller),
                CommandAuthorizer.isAdmin(caller)));
    }
}

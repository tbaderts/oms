package org.example.oms.security;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.example.common.model.cmd.Command;
import org.example.oms.api.CommandForbiddenException;
import org.example.oms.service.command.CommandRegistry;
import org.example.oms.service.command.CommandType;
import org.example.oms.service.commandlog.CommandLogWriter;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Decides whether the caller of the command API may send a command, by its type (SPEC-0098): allowed
 * when the caller holds at least one of the roles on the type's registry entry
 * ({@link CommandType#roles()}). Deny by default: a type without an entry, or whose entry declares no
 * role, is refused for every caller, and so is a caller without an OMS role.
 *
 * <p>Called by the command controller before dispatch. Kafka and scheduler commands never come here.
 * A refusal writes one WARN line (principal, type, order id, the roles held and those required) and
 * throws {@link CommandForbiddenException}.
 */
@Slf4j
@Component
public class CommandAuthorizer {

    static final String MDC_ORDER_ID = "orderId";

    private final CommandRegistry registry;

    public CommandAuthorizer(CommandRegistry registry) {
        this.registry = registry;
    }

    /**
     * Returns when the caller may send this command over REST.
     *
     * @throws CommandForbiddenException when none of the caller's roles allows the command's type
     */
    public void authorize(Command command, Authentication caller) {
        Set<OmsRole> allowed = registry.find(command).map(CommandType::roles).orElse(Set.of());
        Set<OmsRole> held = held(caller);
        if (allowed.stream().anyMatch(held::contains)) {
            return;
        }
        String type = CommandLogWriter.typeOf(command);
        String orderId = printable(registry.orderIdOf(command));
        List<String> required = allowed.stream().sorted().map(OmsRole::roleName).toList();
        if (orderId != null) {
            MDC.put(MDC_ORDER_ID, orderId);
        }
        try {
            log.warn("Command refused for missing role: principal={} type={} orderId={} roles={} required={}",
                    caller != null ? caller.getName() : null, type, orderId, roleNames(caller), required);
        } finally {
            if (orderId != null) {
                MDC.remove(MDC_ORDER_ID);
            }
        }
        throw new CommandForbiddenException(type, allowed.isEmpty()
                ? "Command type " + type + " is not accepted over the command API"
                : "Command type " + type + " requires one of the roles " + required);
    }

    /**
     * The order id as sent, with every control character replaced by {@code _}: it comes from a
     * caller that was just refused, so it must not be able to forge lines in the audit log.
     */
    static String printable(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder printable = new StringBuilder(value.length());
        value.chars().forEach(c -> printable.append(Character.isISOControl(c) ? '_' : (char) c));
        return printable.toString();
    }

    /** The OMS roles the caller holds; none for no caller. */
    static Set<OmsRole> held(Authentication caller) {
        Set<OmsRole> held = EnumSet.noneOf(OmsRole.class);
        if (caller == null || !caller.isAuthenticated()) {
            return held;
        }
        Set<String> authorities = caller.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        Arrays.stream(OmsRole.values()).filter(role -> authorities.contains(role.authority())).forEach(held::add);
        return held;
    }

    /**
     * Every role the caller's token gave it (not only the OMS roles), without the {@code ROLE_}
     * prefix, so a misconfigured token is diagnosable from the log line.
     */
    static List<String> roleNames(Authentication caller) {
        if (caller == null) {
            return List.of();
        }
        return caller.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority != null && authority.startsWith(TokenRolesConverter.ROLE_PREFIX))
                .map(authority -> authority.substring(TokenRolesConverter.ROLE_PREFIX.length()))
                .toList();
    }
}

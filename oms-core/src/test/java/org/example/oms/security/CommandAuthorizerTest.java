package org.example.oms.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.Execution;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCorrectCmd;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.ExecutionWhackCmd;
import org.example.common.model.cmd.Order;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCancelCmd;
import org.example.common.model.cmd.OrderCancelRejectCmd;
import org.example.common.model.cmd.OrderCancelRequestCmd;
import org.example.common.model.cmd.OrderCloseCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderExpireCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.model.cmd.OrderRejectCmd;
import org.example.common.model.cmd.OrderReplaceCmd;
import org.example.common.model.cmd.OrderReplaceRequestCmd;
import org.example.oms.api.CommandForbiddenException;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.service.command.CommandRegistrations;
import org.example.oms.service.command.CommandRegistry;
import org.example.oms.service.command.CommandType;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * SPEC-0098 AC-4 and AC-8: each command type is allowed exactly to the roles of the approved table,
 * over the real registry entries; anything else is refused with one WARN line.
 */
class CommandAuthorizerTest {

    /** The approved table (proposal, "What Changes"): the role allowed each of the 15 types. */
    private static final Map<String, OmsRole> APPROVED = Map.ofEntries(
            Map.entry("OrderCreateCmd", OmsRole.CLIENT),
            Map.entry("OrderCancelRequestCmd", OmsRole.CLIENT),
            Map.entry("OrderReplaceRequestCmd", OmsRole.CLIENT),
            Map.entry("OrderPlaceCmd", OmsRole.TRADER),
            Map.entry("OrderAcceptCmd", OmsRole.VENUE),
            Map.entry("OrderRejectCmd", OmsRole.VENUE),
            Map.entry("ExecutionCreateCmd", OmsRole.VENUE),
            Map.entry("OrderCancelCmd", OmsRole.VENUE),
            Map.entry("OrderCancelRejectCmd", OmsRole.VENUE),
            Map.entry("OrderReplaceCmd", OmsRole.VENUE),
            Map.entry("ExecutionBustCmd", OmsRole.OPS),
            Map.entry("ExecutionWhackCmd", OmsRole.OPS),
            Map.entry("ExecutionCorrectCmd", OmsRole.OPS),
            Map.entry("OrderExpireCmd", OmsRole.OPS),
            Map.entry("OrderCloseCmd", OmsRole.OPS));

    private static final List<CommandType<?, ?>> TYPES = CommandRegistrations.types(
            mock(OrderCreateCommandProcessor.class), mock(ExecutionCommandProcessor.class),
            mock(OrderPlaceCommandProcessor.class), mock(OrderLifecycleCommandProcessor.class),
            mock(ExecutionLifecycleCommandProcessor.class), mock(OrderMapper.class));

    private final CommandAuthorizer authorizer = new CommandAuthorizer(new CommandRegistry(TYPES));

    /** One command of each of the 15 types, naming order ORD-1 where the type names an order. */
    static List<Command> commands() {
        return List.of(
                new OrderCreateCmd().type("OrderCreateCmd").order(new Order()),
                new OrderCancelRequestCmd().type("OrderCancelRequestCmd").orderId("ORD-1"),
                new OrderReplaceRequestCmd().type("OrderReplaceRequestCmd").orderId("ORD-1"),
                new OrderPlaceCmd().type("OrderPlaceCmd").orderId("ORD-1"),
                new OrderAcceptCmd().type("OrderAcceptCmd").orderId("ORD-1"),
                new OrderRejectCmd().type("OrderRejectCmd").orderId("ORD-1"),
                new ExecutionCreateCmd().type("ExecutionCreateCmd").execution(new Execution().orderId("ORD-1")),
                new OrderCancelCmd().type("OrderCancelCmd").orderId("ORD-1"),
                new OrderCancelRejectCmd().type("OrderCancelRejectCmd").orderId("ORD-1"),
                new OrderReplaceCmd().type("OrderReplaceCmd").orderId("ORD-1"),
                new ExecutionBustCmd().type("ExecutionBustCmd").orderId("ORD-1"),
                new ExecutionWhackCmd().type("ExecutionWhackCmd").orderId("ORD-1"),
                new ExecutionCorrectCmd().type("ExecutionCorrectCmd").orderId("ORD-1"),
                new OrderExpireCmd().type("OrderExpireCmd").orderId("ORD-1"),
                new OrderCloseCmd().type("OrderCloseCmd").orderId("ORD-1"));
    }

    static Stream<Arguments> typesByRole() {
        List<Arguments> arguments = new ArrayList<>();
        for (Command command : commands()) {
            for (OmsRole role : OmsRole.values()) {
                arguments.add(Arguments.of(command.getType(), role, command));
            }
        }
        return arguments.stream();
    }

    private static Authentication caller(String name, String... authorities) {
        TestingAuthenticationToken token = new TestingAuthenticationToken(name, "n/a", authorities);
        token.setAuthenticated(true);
        return token;
    }

    private static Authentication holding(OmsRole... roles) {
        return caller("u-1", Arrays.stream(roles).map(OmsRole::authority).toArray(String[]::new));
    }

    @Test
    void theFifteenCommandsCoverEveryRegisteredType() {
        assertEquals(15, commands().stream().map(Command::getType).distinct().count());
        assertEquals(APPROVED.keySet(), Set.copyOf(TYPES.stream().map(CommandType::name).toList()));
    }

    @ParameterizedTest(name = "{0} as {1}")
    @MethodSource("typesByRole")
    void eachRoleIsAllowedExactlyItsTable(String type, OmsRole role, Command command) {
        if (APPROVED.get(type) == role) {
            assertDoesNotThrow(() -> authorizer.authorize(command, holding(role)));
        } else {
            CommandForbiddenException refused =
                    assertThrows(CommandForbiddenException.class, () -> authorizer.authorize(command, holding(role)));
            assertEquals(type, refused.getCommandType());
            assertEquals("Command type " + type + " requires one of the roles [" + APPROVED.get(type).roleName() + "]",
                    refused.getMessage());
        }
    }

    @Test
    void tokenWithoutOmsRoleIsForbiddenEverything() {
        for (Command command : commands()) {
            assertThrows(CommandForbiddenException.class, () -> authorizer.authorize(command, caller("u-1")), command.getType());
            assertThrows(CommandForbiddenException.class,
                    () -> authorizer.authorize(command, caller("u-1", "ROLE_offline_access", "oms-ops", "ROLE_OMS-OPS")),
                    command.getType() + ": other roles, an unprefixed or a differently cased name are no OMS role");
            assertThrows(CommandForbiddenException.class, () -> authorizer.authorize(command, null), command.getType());
        }
    }

    @Test
    void unionOfRoles() {
        Authentication clientAndVenue = holding(OmsRole.CLIENT, OmsRole.VENUE);
        for (Command command : commands()) {
            OmsRole role = APPROVED.get(command.getType());
            if (role == OmsRole.CLIENT || role == OmsRole.VENUE) {
                assertDoesNotThrow(() -> authorizer.authorize(command, clientAndVenue), command.getType());
            } else {
                assertThrows(CommandForbiddenException.class, () -> authorizer.authorize(command, clientAndVenue), command.getType());
            }
        }
    }

    /** "The mapping removed from configuration": the type's registry entry declares no role. */
    @Test
    void typeWithEmptyRoleSetIsForbiddenForEveryRole() {
        List<CommandType<?, ?>> types = new ArrayList<>(TYPES);
        types.replaceAll(type -> type.model() == OrderAcceptCmd.class
                ? CommandType.of(OrderAcceptCmd.class, org.example.common.model.msg.OrderAcceptCmd.class)
                        .fromAvro(m -> new OrderAcceptCmd()).orderId(OrderAcceptCmd::getOrderId)
                        .handler((c, origin) -> null).roles()
                        .refusal(org.example.oms.service.command.RefusalPolicy.KEPT).build()
                : type);
        CommandAuthorizer unmapped = new CommandAuthorizer(new CommandRegistry(types));
        OrderAcceptCmd accept = new OrderAcceptCmd().type("OrderAcceptCmd").orderId("ORD-1");

        CommandForbiddenException refused = assertThrows(CommandForbiddenException.class,
                () -> unmapped.authorize(accept, holding(OmsRole.values())));
        assertEquals("Command type OrderAcceptCmd is not accepted over the command API", refused.getMessage());
        for (OmsRole role : OmsRole.values()) {
            assertThrows(CommandForbiddenException.class, () -> unmapped.authorize(accept, holding(role)), role.name());
        }
        // The other types keep their roles.
        assertDoesNotThrow(() -> unmapped.authorize(new OrderRejectCmd().type("OrderRejectCmd").orderId("ORD-1"), holding(OmsRole.VENUE)));
    }

    /** A type without a registry entry (the quotes have none; here OrderCloseCmd is left out) is refused for every role. */
    @Test
    void unregisteredTypeIsForbidden() {
        CommandAuthorizer partial = new CommandAuthorizer(new CommandRegistry(
                TYPES.stream().filter(type -> type.model() != OrderCloseCmd.class).toList()));
        OrderCloseCmd close = new OrderCloseCmd().type("OrderCloseCmd").orderId("ORD-1");
        CommandForbiddenException refused = assertThrows(CommandForbiddenException.class,
                () -> partial.authorize(close, holding(OmsRole.values())));
        assertEquals("Command type OrderCloseCmd is not accepted over the command API", refused.getMessage());
    }

    /** AC-8 */
    @Test
    void refusalWritesExactlyOneWarnLine() {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger(CommandAuthorizer.class);
        logger.addAppender(logs);
        try {
            ExecutionCreateCmd fill = new ExecutionCreateCmd().type("ExecutionCreateCmd").execution(new Execution().orderId("ORD-7"));
            assertThrows(CommandForbiddenException.class,
                    () -> authorizer.authorize(fill, caller("trader-1", OmsRole.CLIENT.authority(), "ROLE_offline_access")));
            assertEquals(1, logs.list.size(), "one line per refusal");
            ILoggingEvent line = logs.list.get(0);
            assertEquals(Level.WARN, line.getLevel());
            String message = line.getFormattedMessage();
            assertTrue(message.contains("principal=trader-1"), message);
            assertTrue(message.contains("type=ExecutionCreateCmd"), message);
            assertTrue(message.contains("orderId=ORD-7"), message);
            assertTrue(message.contains("roles=[oms-client, offline_access]"), message);
            assertTrue(message.contains("required=[oms-venue]"), message);
            assertEquals("ORD-7", line.getMDCPropertyMap().get("orderId"), "orderId in the MDC (P-15)");
            assertNull(org.slf4j.MDC.get("orderId"), "the MDC is cleared after the line");

            logs.list.clear();
            assertThrows(CommandForbiddenException.class,
                    () -> authorizer.authorize(new OrderCreateCmd().type("OrderCreateCmd").order(new Order()), holding(OmsRole.VENUE)));
            assertEquals(1, logs.list.size());
            assertTrue(logs.list.get(0).getFormattedMessage().contains("orderId=null"), logs.list.get(0).getFormattedMessage());
            assertNull(logs.list.get(0).getMDCPropertyMap().get("orderId"));

            logs.list.clear();
            authorizer.authorize(new OrderCreateCmd().type("OrderCreateCmd").order(new Order()), holding(OmsRole.CLIENT));
            assertEquals(List.of(), logs.list, "nothing logged for an allowed command");

            logs.list.clear();
            ExecutionCreateCmd forged = new ExecutionCreateCmd().type("ExecutionCreateCmd")
                    .execution(new Execution().orderId("ORD-8\r\n2026-12-06 WARN forged line"));
            assertThrows(CommandForbiddenException.class, () -> authorizer.authorize(forged, holding(OmsRole.CLIENT)));
            String forgedMessage = logs.list.get(0).getFormattedMessage();
            assertTrue(forgedMessage.contains("orderId=ORD-8__2026-12-06 WARN forged line"), forgedMessage);
            assertTrue(forgedMessage.chars().noneMatch(Character::isISOControl), "no control character from the request in the audit line");
        } finally {
            logger.detachAppender(logs);
        }
    }

    /** Every subset of the OMS roles, the empty one included (SPEC-0130). */
    static Stream<Set<OmsRole>> roleSets() {
        OmsRole[] all = OmsRole.values();
        List<Set<OmsRole>> sets = new ArrayList<>();
        for (int mask = 0; mask < (1 << all.length); mask++) {
            Set<OmsRole> set = java.util.EnumSet.noneOf(OmsRole.class);
            for (int bit = 0; bit < all.length; bit++) {
                if ((mask & (1 << bit)) != 0) {
                    set.add(all[bit]);
                }
            }
            sets.add(set);
        }
        return sets.stream();
    }

    /** SPEC-0130: the types reported as allowed are exactly those of the approved table for the roles held. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("roleSets")
    void allowedTypesAreTheApprovedTableForTheRolesHeld(Set<OmsRole> roles) {
        List<String> expected = APPROVED.entrySet().stream()
                .filter(entry -> roles.contains(entry.getValue()))
                .map(Map.Entry::getKey).sorted().toList();

        assertEquals(expected, authorizer.allowedTypes(holding(roles.toArray(OmsRole[]::new))));
    }

    /** SPEC-0130: admin access is the role ADMIN_PATHS require, oms-ops. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("roleSets")
    void adminIsTheRoleTheAdminPathsRequire(Set<OmsRole> roles) {
        assertEquals(OmsRole.OPS, org.example.oms.config.SecurityConfig.ADMIN_ROLE);
        assertEquals(roles.contains(OmsRole.OPS), CommandAuthorizer.isAdmin(holding(roles.toArray(OmsRole[]::new))));
    }

    @Test
    void noCallerHasNothing() {
        assertEquals(List.of(), authorizer.allowedTypes(null));
        assertEquals(false, CommandAuthorizer.isAdmin(null));
    }
}

package org.example.oms.api;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;

import org.example.oms.mapper.OrderMapper;
import org.example.oms.security.CommandAuthorizer;
import org.example.oms.security.OmsRole;
import org.example.oms.service.command.CommandRegistrations;
import org.example.oms.service.command.CommandRegistry;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * SPEC-0130 AC-1, AC-2 and AC-4: {@code GET /api/query/me} answers what the caller may do, from the
 * real registry entries. The filter chain is not part of this test (see
 * {@code EntitlementsMatchEnforcementWebTest}); the caller is put in the security context directly.
 */
class UserQueryControllerWebMvcTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        CommandRegistry registry = new CommandRegistry(CommandRegistrations.types(
                mock(OrderCreateCommandProcessor.class), mock(ExecutionCommandProcessor.class),
                mock(OrderPlaceCommandProcessor.class), mock(OrderLifecycleCommandProcessor.class),
                mock(ExecutionLifecycleCommandProcessor.class), mock(OrderMapper.class)));
        mockMvc = MockMvcBuilders.standaloneSetup(new UserQueryController(new CommandAuthorizer(registry)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signedIn(String name, OmsRole... roles) {
        TestingAuthenticationToken caller = new TestingAuthenticationToken(name, "n/a",
                Arrays.stream(roles).map(OmsRole::authority).toArray(String[]::new));
        caller.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(caller);
    }

    @Test
    void traderGetsItsCommandTypesAndNoAdmin() throws Exception {
        signedIn("trader-1", OmsRole.CLIENT, OmsRole.TRADER);

        mockMvc.perform(get("/api/query/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user").value("trader-1"))
                .andExpect(jsonPath("$.commandTypes").value(org.hamcrest.Matchers.contains(
                        "OrderCancelRequestCmd", "OrderCreateCmd", "OrderPlaceCmd", "OrderReplaceRequestCmd")))
                .andExpect(jsonPath("$.commandTypes", not(hasItem("ExecutionBustCmd"))))
                .andExpect(jsonPath("$.admin").value(false));
    }

    @Test
    void opsGetsAdminAndItsCommandTypes() throws Exception {
        signedIn("ops-1", OmsRole.OPS);

        mockMvc.perform(get("/api/query/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user").value("ops-1"))
                .andExpect(jsonPath("$.commandTypes").value(org.hamcrest.Matchers.contains(
                        "ExecutionBustCmd", "ExecutionCorrectCmd", "ExecutionWhackCmd", "OrderCloseCmd", "OrderExpireCmd")))
                .andExpect(jsonPath("$.admin").value(true));
    }

    @Test
    void noOmsRoleGetsNothing() throws Exception {
        signedIn("guest-1");

        mockMvc.perform(get("/api/query/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user").value("guest-1"))
                .andExpect(jsonPath("$.commandTypes").isEmpty())
                .andExpect(jsonPath("$.admin").value(false));
    }
}

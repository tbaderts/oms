package org.example.oms.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.example.common.model.cmd.Command;
import org.example.oms.api.UserQueryController;
import org.example.oms.config.OmsJwtAuthenticationConverter;
import org.example.oms.config.ProblemAuthenticationEntryPoint;
import org.example.oms.config.SecurityConfig;
import org.example.oms.config.WebConfig;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.service.command.CommandRegistrations;
import org.example.oms.service.command.CommandRegistry;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.example.oms.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0130 AC-3 and AC-4: what {@code GET /api/query/me} reports is what oms-core enforces, for every
 * combination of the OMS roles. Real signed tokens go through the real {@link SecurityConfig} filter
 * chain (as {@code SecurityConfigWebTest}, without a database); the command types are compared with
 * what {@link CommandAuthorizer#authorize} accepts over the real registry entries, and admin with
 * whether the chain refuses an Admin path with 403.
 */
@SpringJUnitWebConfig(EntitlementsMatchEnforcementWebTest.Context.class)
class EntitlementsMatchEnforcementWebTest {

    private static final TestJwtIssuer ISSUER = TestJwtIssuer.start();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        ISSUER.properties().forEach((key, value) -> registry.add(key, () -> value));
    }

    static CommandRegistry registry() {
        return new CommandRegistry(CommandRegistrations.types(
                mock(OrderCreateCommandProcessor.class), mock(ExecutionCommandProcessor.class),
                mock(OrderPlaceCommandProcessor.class), mock(OrderLifecycleCommandProcessor.class),
                mock(ExecutionLifecycleCommandProcessor.class), mock(OrderMapper.class)));
    }

    /** Not a {@code @Configuration} and no scanned controller, as in {@code SecurityConfigWebTest}. */
    @EnableWebMvc
    @Import({SecurityConfig.class, WebConfig.class, OmsJwtAuthenticationConverter.class,
        ProblemAuthenticationEntryPoint.class, TokenRolesConverter.class, ForbiddenAccessHandler.class})
    static class Context {
        @Bean
        CommandAuthorizer commandAuthorizer() {
            return new CommandAuthorizer(registry());
        }

        @Bean
        UserQueryController userQueryController(CommandAuthorizer commandAuthorizer) {
            return new UserQueryController(commandAuthorizer);
        }

        /** An Admin operation: the chain decides whether it is reached. */
        @Bean
        RouterFunction<ServerResponse> adminStub() {
            return RouterFunctions.route()
                    .GET("/api/query/admin/outbox/summary", request -> ServerResponse.ok().body("ok"))
                    .build();
        }

        @Bean
        JsonMapper jsonMapper() {
            return JSON;
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    /** The authorizer the answer is checked against: separate from the one the controller uses. */
    private final CommandAuthorizer enforcement = new CommandAuthorizer(registry());

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    static java.util.stream.Stream<Set<OmsRole>> roleSets() {
        return CommandAuthorizerTest.roleSets();
    }

    private List<String> acceptedTypes(Set<OmsRole> roles) {
        TestingAuthenticationToken caller = new TestingAuthenticationToken("u-1", "n/a",
                roles.stream().map(OmsRole::authority).toArray(String[]::new));
        caller.setAuthenticated(true);
        List<String> accepted = new ArrayList<>();
        for (Command command : CommandAuthorizerTest.commands()) {
            try {
                enforcement.authorize(command, caller);
                accepted.add(command.getType());
            } catch (org.example.oms.api.CommandForbiddenException refused) {
                // not accepted
            }
        }
        return accepted.stream().sorted().toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("roleSets")
    void answerMatchesWhatIsEnforced(Set<OmsRole> roles) throws Exception {
        String bearer = ISSUER.bearer("user-1", roles.toArray(OmsRole[]::new));

        MvcResult me = mockMvc.perform(get("/api/query/me").header("Authorization", bearer)).andReturn();
        assertEquals(200, me.getResponse().getStatus(), me.getResponse().getContentAsString());
        JsonNode answer = JSON.readTree(me.getResponse().getContentAsString());
        List<String> reported = new ArrayList<>();
        answer.get("commandTypes").forEach(type -> reported.add(type.asString()));

        assertEquals("user-1", answer.get("user").asString());
        assertEquals(acceptedTypes(roles), reported, "command types for " + roles);
        int admin = mockMvc.perform(get("/api/query/admin/outbox/summary").header("Authorization", bearer))
                .andReturn().getResponse().getStatus();
        assertEquals(admin != 403, answer.get("admin").asBoolean(), "admin for " + roles + " (admin path: " + admin + ")");
    }

    @Test
    void noTokenIs401() throws Exception {
        MvcResult refused = mockMvc.perform(get("/api/query/me")).andReturn();
        assertEquals(401, refused.getResponse().getStatus());
        assertTrue(refused.getResponse().getHeader("WWW-Authenticate").startsWith("Bearer"));
    }

    @Test
    void everyRoleSetIsCovered() {
        assertEquals(1 << OmsRole.values().length, roleSets().count());
        assertTrue(roleSets().anyMatch(Set::isEmpty));
        assertTrue(Arrays.stream(OmsRole.values()).allMatch(role -> roleSets().anyMatch(set -> set.contains(role))));
    }
}

package org.omslab.core.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.ServerSocket;

import org.omslab.common.model.cmd.CommandRedriveResult;
import org.omslab.common.model.cmd.OutboxRedriveResult;
import org.omslab.core.admin.AdminNotFoundException;
import org.omslab.core.admin.CommandRedriveService;
import org.omslab.core.admin.DeadLetterUnavailableException;
import org.omslab.core.admin.NotRedrivableException;
import org.omslab.core.admin.OutboxNotParkedException;
import org.omslab.core.admin.OutboxRedriveService;
import org.omslab.core.config.OmsJwtAuthenticationConverter;
import org.omslab.core.config.ProblemAuthenticationEntryPoint;
import org.omslab.core.config.SecurityConfig;
import org.omslab.core.config.WebConfig;
import org.omslab.core.security.ForbiddenAccessHandler;
import org.omslab.core.security.OmsRole;
import org.omslab.core.security.TokenRolesConverter;
import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0099 AC-6, AC-7: the redrive endpoints behind the real {@link SecurityConfig} filter chain,
 * with the services mocked: the problem type of each refusal, 401 without a token before any service
 * runs, and the token's principal handed to the service for the audit line.
 */
@SpringJUnitWebConfig(RedriveControllerWebMvcTest.Context.class)
class RedriveControllerWebMvcTest {

    private static final String OUTBOX = "/api/command/admin/outbox/messages/{id}/redrive";
    private static final String COMMAND = "/api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive";
    private static final String DLT = "commands.oms-core.DLT";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestJwtIssuer.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + closedPort() + "/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.audiences", () -> TestJwtIssuer.AUDIENCE);
    }

    /** Not a {@code @Configuration}, so oms-core's component scan of the test classpath ignores it. */
    @EnableWebMvc
    @Import({SecurityConfig.class, WebConfig.class, OmsJwtAuthenticationConverter.class,
        ProblemAuthenticationEntryPoint.class, TokenRolesConverter.class, ForbiddenAccessHandler.class,
        GlobalExceptionHandler.class})
    static class Context {
        @Bean
        OutboxRedriveService outboxRedriveService() {
            return mock(OutboxRedriveService.class);
        }

        @Bean
        CommandRedriveService commandRedriveService() {
            return mock(CommandRedriveService.class);
        }

        @Bean
        RedriveController redriveController(OutboxRedriveService outbox, CommandRedriveService command) {
            return new RedriveController(outbox, command);
        }

        /** As Spring Boot configures it: the generated interface is {@code @Validated}, path bounds are checked. */
        @Bean
        static MethodValidationPostProcessor methodValidationPostProcessor() {
            MethodValidationPostProcessor processor = new MethodValidationPostProcessor();
            processor.setProxyTargetClass(true);
            return processor;
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired OutboxRedriveService outbox;
    @Autowired CommandRedriveService command;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        reset(outbox, command);
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private static RequestPostProcessor ops(String name) {
        return jwt().jwt(token -> token.subject(name)).authorities(new SimpleGrantedAuthority(OmsRole.OPS.authority()));
    }

    @Test
    void problemTypesForEachRefusal() throws Exception {
        when(outbox.redrive(1L, "ops-1")).thenThrow(new AdminNotFoundException("No outbox message 1"));
        when(outbox.redrive(2L, "ops-1")).thenThrow(new OutboxNotParkedException("not parked"));
        when(command.redrive("orders.oms-core.DLT", 0, 1L, "ops-1")).thenThrow(new NotRedrivableException("other topic"));
        when(command.redrive(DLT, 0, 9L, "ops-1")).thenThrow(new AdminNotFoundException("no record"));
        when(command.redrive(DLT, 0, 3L, "ops-1")).thenThrow(new DeadLetterUnavailableException("down"));

        mockMvc.perform(post(OUTBOX, 1).with(ops("ops-1")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:oms:error:not-found"));
        mockMvc.perform(post(OUTBOX, 2).with(ops("ops-1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:not-parked"))
                .andExpect(jsonPath("$.title").value("Not Parked"));
        mockMvc.perform(post(COMMAND, "orders.oms-core.DLT", 0, 1).with(ops("ops-1")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("urn:oms:error:not-redrivable"))
                .andExpect(jsonPath("$.title").value("Not Redrivable"));
        mockMvc.perform(post(COMMAND, DLT, 0, 9).with(ops("ops-1")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:oms:error:not-found"));
        mockMvc.perform(post(COMMAND, DLT, 0, 3).with(ops("ops-1")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("urn:oms:error:kafka-unavailable"));
    }

    @Test
    void unauthenticatedIs401AndServiceNotCalled() throws Exception {
        mockMvc.perform(post(OUTBOX, 7))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.type").value("urn:oms:error:unauthorized"));
        mockMvc.perform(post(COMMAND, DLT, 0, 7))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(outbox, command);
    }

    @Test
    void withoutOpsRoleIs403AndServiceNotCalled() throws Exception {
        RequestPostProcessor trader = jwt().jwt(token -> token.subject("trader-1"))
                .authorities(new SimpleGrantedAuthority(OmsRole.CLIENT.authority()));
        mockMvc.perform(post(OUTBOX, 7).with(trader))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("urn:oms:error:forbidden"));
        mockMvc.perform(post(COMMAND, DLT, 0, 7).with(trader))
                .andExpect(status().isForbidden());
        verifyNoInteractions(outbox, command);
    }

    @Test
    void principalFromTokenIsPassedToService() throws Exception {
        when(outbox.redrive(7L, "ops-7")).thenReturn(OutboxRedriveResult.builder()
                .outboxId(7L).topic("orders").messageKey("O-1").orderVersion(2L).heldBehind(1).build());
        when(command.redrive(DLT, 1, 17L, "ops-7")).thenReturn(CommandRedriveResult.builder()
                .deadLetterTopic(DLT).deadLetterPartition(1).deadLetterOffset(17L)
                .topic("commands").partition(3).offset(99L).key("O-1").build());

        mockMvc.perform(post(OUTBOX, 7).with(ops("ops-7")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outboxId").value(7))
                .andExpect(jsonPath("$.heldBehind").value(1));
        mockMvc.perform(post(COMMAND, DLT, 1, 17).with(ops("ops-7")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.topic").value("commands"))
                .andExpect(jsonPath("$.partition").value(3))
                .andExpect(jsonPath("$.offset").value(99));

        verify(outbox).redrive(7L, "ops-7");
        verify(command).redrive(DLT, 1, 17L, "ops-7");
    }

    @Test
    void outOfRangePathParametersAre400WithoutCallingTheService() throws Exception {
        mockMvc.perform(post(OUTBOX, 0).with(ops("ops-1"))).andExpect(status().isBadRequest());
        mockMvc.perform(post(COMMAND, DLT, -1, 0).with(ops("ops-1"))).andExpect(status().isBadRequest());
        verifyNoInteractions(outbox, command);
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}

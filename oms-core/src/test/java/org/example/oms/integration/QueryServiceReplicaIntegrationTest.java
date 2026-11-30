package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

import org.example.oms.archive.ArchivePreconditions;
import org.example.oms.archive.ReplicaVerifier;
import org.example.oms.archive.RetentionJob;
import org.example.oms.archive.RetentionJob.Outcome;
import org.example.oms.service.leadership.Leadership;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.WebApplicationContext;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * SPEC-0021 AC-8, AC-9: the query service on the replica. This class's context is the primary (it
 * writes, archives and beats); a query instance reads this world's replica database, subscribed to
 * the primary as in compose.
 */
class QueryServiceReplicaIntegrationTest extends AbstractArchiveIntegrationTest {

    private static final String WORLD = "query_replica";
    private static final String SUBSCRIPTION = "oms_history_" + WORLD;

    private static ConfigurableApplicationContext query;

    @DynamicPropertySource
    static void world(DynamicPropertyRegistry registry) {
        archiveWorld(registry, WORLD);
    }

    @AfterAll
    static void stopQueryInstance() {
        if (query != null) {
            query.close();
            query = null;
        }
        ReplicaTestSupport.dropSubscription(WORLD);
    }

    @Autowired PlatformTransactionManager transactionManager;
    @Autowired Leadership leadership;
    @Autowired Clock clock;

    @BeforeEach
    void startQueryInstance() {
        if (query == null) {
            var p = replica.properties();
            query = QueryInstance.start(p.url(), p.username(), p.password(),
                    Map.of("oms.query.max-replication-lag", "PT3S", "oms.query.subscription", SUBSCRIPTION));
        }
    }

    /** AC-8: an order stays readable on the query service after the primary archives it. */
    @Test
    void archivedOrderStaysReadableOnQueryService() throws Exception {
        String orderId = closedFilledOrder();
        awaitReplicated(orderId);
        awaitUntil(() -> status(queryMvc(), "/api/query/orders/" + orderId) == 200, orderId + " on the query service");
        JsonNode eventsBefore = json(queryMvc(), "/api/query/orders/" + orderId + "/events");
        JsonNode executionsBefore = json(queryMvc(), "/api/query/executions?orderId=" + orderId);
        assertTrue(eventsBefore.size() > 0 && executionsBefore.size() > 0);

        Map<String, Outcome> outcomes = archiver().run();

        assertEquals(Outcome.ARCHIVED, outcomes.get(orderId));
        assertEquals(404, status(mockMvc(), "/api/query/orders/" + orderId), "gone from the primary");
        JsonNode order = json(queryMvc(), "/api/query/orders/" + orderId);
        assertEquals(orderId, order.get("orderId").asString());
        assertEquals("CLOSED", order.get("state").asString());
        assertEquals(eventsBefore, json(queryMvc(), "/api/query/orders/" + orderId + "/events"));
        assertEquals(executionsBefore, json(queryMvc(), "/api/query/executions?orderId=" + orderId));
    }

    /** AC-9: health shows the lag, goes DOWN when replication stops, and recovers. */
    @Test
    void healthReportsLagAndGoesDownWhenReplicationStops() throws Exception {
        awaitUntil(() -> status(queryMvc(), "/actuator/health") == 200, "query service UP");
        JsonNode up = json(queryMvc(), "/actuator/health/replica").get("components").get("replication");
        assertEquals("UP", up.get("status").asString());
        long lag = up.at("/details/lagMillis").asLong();
        assertTrue(lag <= 3000, "in sync: " + up);
        assertEquals(3000, up.at("/details/maxLagMillis").asLong());
        assertTrue(up.at("/details/subscriptionActive").asBoolean(), up::toString);

        try {
            replicaAdmin().execute("ALTER SUBSCRIPTION " + SUBSCRIPTION + " DISABLE");
            awaitUntil(() -> status(queryMvc(), "/actuator/health") == 503, "query service DOWN");
            JsonNode down = json503(queryMvc(), "/actuator/health/replica").get("components").get("replication");
            assertEquals("DOWN", down.get("status").asString());
            assertEquals("lag-exceeded", down.at("/details/reason").asString());
            assertTrue(down.at("/details/lagMillis").asLong() > 3000, down::toString);
        } finally {
            replicaAdmin().execute("ALTER SUBSCRIPTION " + SUBSCRIPTION + " ENABLE");
        }
        awaitUntil(() -> status(queryMvc(), "/actuator/health") == 200, "query service UP again");
        assertEquals("UP", json(queryMvc(), "/actuator/health/replica").get("components").get("replication").get("status").asString());
    }

    private RetentionJob archiver() {
        return new RetentionJob(jdbc, transactionManager, leadership, Optional.of(new ReplicaVerifier(jdbc, replica.jdbc())),
                new ArchivePreconditions(Optional.empty(), false), new SimpleMeterRegistry(), clock, true, 0, 500, false);
    }

    /** A writable connection to the replica database, to stop and restart its subscription. */
    private JdbcTemplate replicaAdmin() {
        var p = replica.properties();
        return new JdbcTemplate(new DriverManagerDataSource(p.url(), p.username(), p.password()));
    }

    private static MockMvc queryMvc() {
        return MockMvcBuilders.webAppContextSetup((WebApplicationContext) query).build();
    }

    private static int status(MockMvc mvc, String path) {
        try {
            return mvc.perform(get(path)).andReturn().getResponse().getStatus();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode json(MockMvc mvc, String path) throws Exception {
        MvcResult result = mvc.perform(get(path)).andReturn();
        assertEquals(200, result.getResponse().getStatus(), path);
        return new ObjectMapper().readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode json503(MockMvc mvc, String path) throws Exception {
        MvcResult result = mvc.perform(get(path)).andReturn();
        assertEquals(503, result.getResponse().getStatus(), path);
        return new ObjectMapper().readTree(result.getResponse().getContentAsString());
    }
}

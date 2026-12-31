package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.omslab.core.config.CommandListener;
import org.omslab.core.config.KafkaTopicsConfig;
import org.omslab.core.service.OutboxDeadLetterPublisher;
import org.omslab.core.service.OutboxRelay;
import org.omslab.core.service.endofday.EndOfDayScheduler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * SPEC-0021 AC-1 to AC-4: oms-core in the read-only {@code query} profile. The class runs in the
 * default world (SPEC-0113); its context, in the default profile, writes the orders, and a query
 * instance reads the same database. The database is the
 * primary here, not a replica: what these criteria check is the profile, and a read-only session
 * behaves the same on either.
 */
class QueryProfileIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static ConfigurableApplicationContext query;
    private static int changelogRowsBeforeStart;

    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;

    @BeforeEach
    void startQueryInstance() {
        if (query == null) {
            changelogRowsBeforeStart = jdbc.queryForObject("select count(*) from databasechangelog", Integer.class);
            query = QueryInstance.start(
                    environment.getProperty("spring.datasource.url"),
                    environment.getProperty("spring.datasource.username"),
                    environment.getProperty("spring.datasource.password"),
                    // SPEC-0136: limits of its own, set as an operator would, for sessionsAreReadOnlyAndBounded.
                    Map.of("DB_STATEMENT_TIMEOUT_MS", "7000", "DB_CONNECTION_TIMEOUT_MS", "1500"));
        }
    }

    @AfterAll
    static void stopQueryInstance() {
        if (query != null) {
            query.close();
            query = null;
        }
    }

    /** AC-1: no Kafka client or listener, no job, no migration, no leadership. */
    @Test
    void startsWithoutWriteSide() throws Exception {
        for (Class<?> type : List.of(CommandListener.class, OutboxRelay.class, OutboxDeadLetterPublisher.class,
                KafkaTopicsConfig.class, EndOfDayScheduler.class)) {
            assertEquals(0, query.getBeanNamesForType(type).length, () -> type.getSimpleName() + " in the query profile");
        }
        for (String name : List.of("org.omslab.core.archive.ReplicaSchema", "org.omslab.core.archive.ReplicationHeartbeat")) {
            assertEquals(0, beansOfClassName(name), () -> name + " in the query profile");
        }
        assertFalse(query.containsBean("org.springframework.context.annotation.internalScheduledAnnotationProcessor"),
                "scheduling is off in the query profile");
        for (ScheduledTaskHolder holder : query.getBeansOfType(ScheduledTaskHolder.class).values()) {
            assertTrue(holder.getScheduledTasks().isEmpty(), () -> "scheduled: " + holder.getScheduledTasks());
        }

        assertEquals(changelogRowsBeforeStart, jdbc.queryForObject("select count(*) from databasechangelog", Integer.class),
                "no Liquibase migration ran");
        assertEquals(0, query.getBeanNamesForType(liquibase.integration.spring.SpringLiquibase.class).length,
                "no Liquibase in the query profile");

        JsonNode leadership = json(queryMvc().perform(get("/actuator/health/leadership")).andReturn());
        assertFalse(leadership.at("/components/instanceRoles/details/outboxRelay").asBoolean(true));
        assertFalse(leadership.at("/components/instanceRoles/details/scheduler").asBoolean(true));

        Thread.sleep(3000); // longer than any job's first run in the default profile
        assertTrue(jdbc.queryForObject("select count(*) from pg_stat_activity where application_name = ?",
                Integer.class, QueryInstance.APPLICATION_NAME) > 0, "the query instance is connected");
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from pg_locks l join pg_stat_activity a on a.pid = l.pid "
                        + "where l.locktype = 'advisory' and a.application_name = ?",
                Integer.class, QueryInstance.APPLICATION_NAME), "advisory locks held by the query instance");
    }

    /** AC-2: no command endpoint, no operations endpoint, and nothing written. */
    @Test
    void commandAndAdminEndpointsAre404() throws Exception {
        Map<String, Integer> before = counts();

        MvcResult command = queryMvc().perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"OrderCreateCmd","apiVersion":"1.0.0","order":{
                                  "sessionId":"SES-Q","clOrdId":"CL-Q-1","account":"ACC-Q","symbol":"AAPL",
                                  "side":"BUY","ordType":"LIMIT","price":170,"orderQty":100,"timeInForce":"DAY"}}
                                """))
                .andReturn();
        assertEquals(404, command.getResponse().getStatus());
        assertEquals(404, queryMvc().perform(get("/api/query/admin/outbox/summary")).andReturn().getResponse().getStatus());
        assertEquals(404, queryMvc().perform(get("/api/query/admin/dead-letters")).andReturn().getResponse().getStatus());

        assertEquals(before, counts());
    }

    /** AC-3: every write through the application's datasource fails as a read-only transaction. */
    @Test
    void writesAreRejectedAsReadOnly() {
        JdbcTemplate readOnly = query.getBean(JdbcTemplate.class);
        Map<String, Integer> before = counts();

        for (String write : List.of(
                "insert into replication_heartbeat (id, beat_at) values (1, now())",
                "update orders set account = account",
                "delete from command_log",
                "create table query_profile_probe (i int)")) {
            DataAccessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                    DataAccessException.class, () -> readOnly.execute(write), write);
            assertEquals("25006", sqlState(refused), () -> write + ": " + refused);
        }
        TransactionTemplate readWrite = new TransactionTemplate(query.getBean(PlatformTransactionManager.class));
        readWrite.setReadOnly(false);
        DataAccessException refused = org.junit.jupiter.api.Assertions.assertThrows(DataAccessException.class,
                () -> readWrite.executeWithoutResult(status ->
                        readOnly.update("insert into replication_heartbeat (id, beat_at) values (1, now())")));
        assertEquals("25006", sqlState(refused));

        assertEquals(before, counts());
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_name = 'query_profile_probe'", Integer.class));
    }

    /**
     * SPEC-0136 AC-10: the query service's sessions carry the limits on their waits (here the values
     * the instance was started with, and the default lock limit) and are read-only as before. The
     * profile's own connection-init-sql and the limits do not replace each other.
     */
    @Test
    void sessionsAreReadOnlyAndBounded() throws SQLException {
        JdbcTemplate readOnly = query.getBean(JdbcTemplate.class);

        assertEquals("7s", readOnly.queryForObject("show statement_timeout", String.class));
        assertEquals("3s", readOnly.queryForObject("show lock_timeout", String.class));
        assertEquals("1min", readOnly.queryForObject("show idle_in_transaction_session_timeout", String.class));
        assertEquals(1500, query.getBean(javax.sql.DataSource.class)
                .unwrap(com.zaxxer.hikari.HikariDataSource.class).getConnectionTimeout());

        assertEquals("on", readOnly.queryForObject("show default_transaction_read_only", String.class));
        DataAccessException refused = org.junit.jupiter.api.Assertions.assertThrows(DataAccessException.class,
                () -> readOnly.update("insert into replication_heartbeat (id, beat_at) values (1, now())"));
        assertEquals("25006", sqlState(refused));
    }

    /** AC-4: the query API answers on the query instance exactly as on the default profile. */
    @Test
    void queryApiMatchesDefaultProfile() throws Exception {
        String root = createLiveOrder();
        String child = createLiveOrder(root, "ACC-PRJ");
        assertEquals(201, postFill(root + "-F1", root, "40", null));
        awaitUntil(() -> executionCount(root) == 1, root + " filled");

        for (String path : List.of(
                "/api/query/search",
                "/api/query/search?rootOrderId=" + root,
                "/api/query/executions/search?orderId=" + root,
                "/api/query/executions/search",
                "/api/query/orders/" + root + "/events",
                "/api/query/orders/" + root + "/commands",
                "/api/query/orders/" + root,
                "/api/query/orders/" + child,
                "/api/query/orders/" + root + "/tree")) {
            MvcResult primary = mockMvc().perform(get(path)).andReturn();
            MvcResult replica = queryMvc().perform(get(path)).andReturn();
            assertEquals(200, primary.getResponse().getStatus(), path);
            assertEquals(200, replica.getResponse().getStatus(), () -> path + ": " + body(replica));
            assertEquals(json(primary), json(replica), path);
        }
        assertEquals(2, json(queryMvc().perform(get("/api/query/orders/" + root + "/tree")).andReturn()).size());

        for (String unknown : List.of("/api/query/orders/NOPE", "/api/query/orders/NOPE/tree")) {
            assertEquals(404, mockMvc().perform(get(unknown)).andReturn().getResponse().getStatus(), unknown);
            assertEquals(404, queryMvc().perform(get(unknown)).andReturn().getResponse().getStatus(), unknown);
        }
    }

    /** SPEC-0173 AC-8: a client can read on by id from the query service as from oms-core. */
    @Test
    void readsOnById() throws Exception {
        String root = createLiveOrder();
        createLiveOrder(root, "ACC-PRJ");
        createLiveOrder(root, "ACC-PRJ");
        for (String fill : List.of("F1", "F2")) {
            assertEquals(201, postFill(root + "-" + fill, root, "40", null));
        }
        awaitUntil(() -> executionCount(root) == 2, root + " filled twice");

        for (String search : List.of("/api/query/search?rootOrderId=" + root, "/api/query/executions/search?orderId=" + root)) {
            JsonNode all = json(queryMvc().perform(get(search)).andReturn()).get("content");
            assertTrue(all.size() >= 2, search);
            String older = search + "&id__lt=" + all.get(0).get("id").asLong();

            JsonNode replica = json(queryMvc().perform(get(older)).andReturn());

            assertEquals(json(mockMvc().perform(get(older)).andReturn()), replica, older);
            assertEquals(all.size() - 1, replica.get("content").size(), older);
            for (int i = 1; i < all.size(); i++) {
                assertEquals(all.get(i), replica.get("content").get(i - 1), older);
            }
        }
    }

    /** SPEC-0123 AC-4: the query instance answers the instruments query as the primary does. */
    @Test
    void servesInstruments() throws Exception {
        String path = "/api/query/instruments?symbols=AAPL,F,ZZZZ";
        MvcResult primary = mockMvc().perform(get(path)).andReturn();
        MvcResult replica = queryMvc().perform(get(path)).andReturn();
        assertEquals(200, replica.getResponse().getStatus(), () -> body(replica));
        assertEquals(json(primary), json(replica));
        assertEquals(2, json(replica).size());
        assertEquals("AAPL", json(replica).get(0).get("symbol").asString());
        assertEquals("F", json(replica).get(1).get("symbol").asString());
    }

    /**
     * SPEC-0130 AC-5: the query service answers {@code /api/query/me} as the primary does, through its
     * real filter chain.
     */
    @Test
    void servesTheCallersEntitlements() throws Exception {
        noAmbientCaller();
        String bearer = org.omslab.core.testsupport.TestJwtIssuer.shared()
                .bearer("ops-1", org.omslab.core.security.OmsRole.OPS);
        MockMvc securedQuery = MockMvcBuilders.webAppContextSetup((WebApplicationContext) query)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();
        MockMvc securedPrimary = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();

        MvcResult replica = securedQuery.perform(get("/api/query/me").header("Authorization", bearer)).andReturn();
        MvcResult primary = securedPrimary.perform(get("/api/query/me").header("Authorization", bearer)).andReturn();

        assertEquals(200, replica.getResponse().getStatus(), () -> body(replica));
        assertEquals(json(primary), json(replica));
        assertEquals("ops-1", json(replica).get("user").asString());
        assertTrue(json(replica).get("admin").asBoolean());
        assertTrue(json(replica).get("commandTypes").size() > 0);
    }

    /** AC-9: the replication component exists in the query profile only. */
    @Test
    void defaultProfileHasNoReplicationComponent() throws Exception {
        assertEquals(404, mockMvc().perform(get("/actuator/health/replica")).andReturn().getResponse().getStatus());
        assertEquals(404, mockMvc().perform(get("/actuator/health/replication")).andReturn().getResponse().getStatus());
        assertFalse(webApplicationContext.containsBean("replication"));
        assertTrue(query.containsBean("replication"));
    }

    /**
     * SPEC-0097 AC-5: the query service needs a bearer token on its API, like the command instance;
     * its health needs none.
     */
    @Test
    void queryServiceNeedsATokenButHealthDoesNot() throws Exception {
        noAmbientCaller();
        MockMvc secured = MockMvcBuilders.webAppContextSetup((WebApplicationContext) query)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();
        String bearer = org.omslab.core.testsupport.TestJwtIssuer.shared().bearer("trader-1");
        assertEquals(200, secured.perform(get("/api/query/search").header("Authorization", bearer))
                .andReturn().getResponse().getStatus());
        MvcResult refused = secured.perform(get("/api/query/search")).andReturn();
        assertEquals(401, refused.getResponse().getStatus());
        assertTrue(refused.getResponse().getHeader("WWW-Authenticate").startsWith("Bearer"));
        int health = secured.perform(get("/actuator/health")).andReturn().getResponse().getStatus();
        assertTrue(health != 401, "health without a token: " + health);
    }

    /**
     * SPEC-0105 AC-6: entitlements apply on the query service too. A reader entitled to A1 only, with
     * a token through the query instance's real filter chain, sees O1 and not O2 in the search, and
     * O2 answers 404 as an unknown order would.
     */
    @Test
    void entitlementsApplyOnQueryInstance() throws Exception {
        String run = java.util.UUID.randomUUID().toString().substring(0, 8);
        String a1 = ReferenceDataFixtures.activeAccount(jdbc, "A1-" + run);
        String a2 = ReferenceDataFixtures.activeAccount(jdbc, "A2-" + run);
        String o1 = createLiveOrder(null, a1);
        String o2 = createLiveOrder(null, a2);

        noAmbientCaller();
        MockMvc secured = MockMvcBuilders.webAppContextSetup((WebApplicationContext) query)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();
        String r1 = org.omslab.core.testsupport.TestJwtIssuer.shared()
                .bearerForAccounts("r1", List.of(a1), org.omslab.core.security.OmsRole.TRADER);

        JsonNode page = json(secured.perform(get("/api/query/search?size=500").header("Authorization", r1)).andReturn());
        List<String> ids = new java.util.ArrayList<>();
        page.get("content").forEach(order -> ids.add(order.get("orderId").asString()));
        assertEquals(List.of(o1), ids);
        assertEquals(1, page.get("page").get("totalElements").asLong());

        MvcResult other = secured.perform(get("/api/query/orders/" + o2).header("Authorization", r1)).andReturn();
        MvcResult unknown = secured.perform(get("/api/query/orders/NOPE-" + run).header("Authorization", r1)).andReturn();
        assertEquals(404, other.getResponse().getStatus(), () -> body(other));
        assertEquals(404, unknown.getResponse().getStatus());
        JsonNode otherBody = json(other);
        JsonNode unknownBody = json(unknown);
        assertEquals(new java.util.TreeSet<>(unknownBody.propertyNames()), new java.util.TreeSet<>(otherBody.propertyNames()),
                "same body shape as AC-3");
        assertEquals(unknownBody.get("type"), otherBody.get("type"));
        assertEquals(unknownBody.get("title"), otherBody.get("title"));
        assertEquals(unknown.getResponse().getContentType(), other.getResponse().getContentType());
        assertEquals(200, secured.perform(get("/api/query/orders/" + o1).header("Authorization", r1))
                .andReturn().getResponse().getStatus());
    }

    /** SPEC-0099 AC-8: the redrive operations do not exist on the query service, even for an operator. */
    @Test
    void redriveEndpointsDoNotExist() throws Exception {
        noAmbientCaller();
        MockMvc secured = MockMvcBuilders.webAppContextSetup((WebApplicationContext) query)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .build();
        String ops = org.omslab.core.testsupport.TestJwtIssuer.shared()
                .bearer("ops-1", org.omslab.core.security.OmsRole.OPS);
        Map<String, Integer> before = counts();
        for (String path : java.util.List.of("/api/command/admin/outbox/messages/1/redrive",
                "/api/command/admin/dead-letters/commands.oms-core.DLT/records/0/0/redrive")) {
            assertEquals(404, secured.perform(post(path).header("Authorization", ops)).andReturn().getResponse().getStatus(), path);
        }
        assertEquals(0, beansOfClassName("org.omslab.core.api.RedriveController"));
        assertEquals(before, counts());
    }

    private MockMvc queryMvc() {
        return MockMvcBuilders.webAppContextSetup((WebApplicationContext) query).build();
    }

    private Map<String, Integer> counts() {
        return Map.of(
                "orders", jdbc.queryForObject("select count(*) from orders", Integer.class),
                "order_events", jdbc.queryForObject("select count(*) from order_events", Integer.class),
                "command_log", jdbc.queryForObject("select count(*) from command_log", Integer.class),
                "replication_heartbeat", jdbc.queryForObject("select count(*) from replication_heartbeat", Integer.class));
    }

    private static long beansOfClassName(String className) {
        return java.util.Arrays.stream(query.getBeanDefinitionNames())
                .map(query.getBeanFactory()::getType)
                .filter(type -> type != null && type.getName().equals(className))
                .count();
    }

    private static String sqlState(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode json(MvcResult result) {
        return new ObjectMapper().readTree(body(result));
    }
}

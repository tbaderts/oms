package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.omslab.core.security.OmsRole;
import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0105 AC-1 to AC-5: every order and execution read of the query API returns only what the
 * reader's {@code oms_accounts} claim entitles it to, through the real filter chain and decoder.
 *
 * <p>Fixture: O1 on account A1 and O2 on account A2, each LIVE with one fill, created through the
 * command path. The accounts are unique to the run (registered with {@link ReferenceDataFixtures}),
 * so orders other tests leave in the shared database cannot match a restricted reader. Readers: R1
 * entitled to A1 only, RA to every account ({@code *}), R0 authenticated without the claim.
 */
class QueryEntitlementIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TestJwtIssuer ISSUER = TestJwtIssuer.shared();

    @Autowired JdbcTemplate jdbc;

    private MockMvc secured;
    private String run;
    private String a1;
    private String a2;
    private String o1;
    private String o2;
    private String r1;
    private String ra;
    private String r0;

    @BeforeEach
    void fixture() throws Exception {
        run = UUID.randomUUID().toString().substring(0, 8);
        a1 = ReferenceDataFixtures.activeAccount(jdbc, "A1-" + run);
        a2 = ReferenceDataFixtures.activeAccount(jdbc, "A2-" + run);
        o1 = createLiveOrder(null, a1);
        o2 = createLiveOrder(null, a2);
        assertEquals(201, postFill(execId(o1), o1, "10", null));
        assertEquals(201, postFill(execId(o2), o2, "10", null));
        awaitUntil(() -> executionCount(o1) == 1 && executionCount(o2) == 1, "both fills stored");

        noAmbientCaller();
        secured = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
        r1 = ISSUER.bearerForAccounts("r1", List.of(a1), OmsRole.TRADER);
        ra = ISSUER.bearerForAccounts("ra", List.of("*"), OmsRole.OPS);
        r0 = ISSUER.bearerForAccounts("r0", null, OmsRole.TRADER);
    }

    /** AC-1 */
    @Test
    void restrictedReaderSearchSeesOnlyEntitledOrders() throws Exception {
        JsonNode page = ok(r1, "/api/query/search?size=500");
        assertEquals(List.of(o1), orderIds(page));
        assertEquals(1, page.get("page").get("totalElements").asLong());
    }

    /** AC-2 */
    @Test
    void accountFilterIsIntersectedWithEntitlement() throws Exception {
        JsonNode page = ok(r1, "/api/query/search?account=" + a2);
        assertEquals(List.of(), orderIds(page));
        assertEquals(0, page.get("page").get("totalElements").asLong());

        JsonNode own = ok(r1, "/api/query/search?account=" + a1);
        assertEquals(List.of(o1), orderIds(own), "the reader's own account still filters");
    }

    /** AC-3 */
    @Test
    void unentitledOrderReadsAnswerLikeUnknownOrder() throws Exception {
        String unknown = "NOPE-" + run;
        for (String suffix : List.of("", "/tree", "/events", "/commands")) {
            MvcResult other = get(r1, "/api/query/orders/" + o2 + suffix);
            MvcResult missing = get(r1, "/api/query/orders/" + unknown + suffix);
            assertEquals(404, other.getResponse().getStatus(), "O2" + suffix + ": " + body(other));
            assertEquals(404, missing.getResponse().getStatus(), "unknown" + suffix + ": " + body(missing));
            JsonNode otherBody = JSON.readTree(body(other));
            JsonNode missingBody = JSON.readTree(body(missing));
            assertEquals(keys(missingBody), keys(otherBody), "same body shape" + suffix);
            assertEquals("urn:oms:error:not-found", otherBody.get("type").asString(), suffix);
            assertEquals(missingBody.get("type"), otherBody.get("type"), suffix);
            assertEquals(missingBody.get("title"), otherBody.get("title"), suffix);
            assertEquals(missing.getResponse().getContentType(), other.getResponse().getContentType(), suffix);
        }

        assertEquals(o1, ok(r1, "/api/query/orders/" + o1).get("orderId").asString());
        JsonNode tree = ok(r1, "/api/query/orders/" + o1 + "/tree");
        assertEquals(1, tree.size());
        assertEquals(o1, tree.get(0).get("orderId").asString());
        JsonNode events = ok(r1, "/api/query/orders/" + o1 + "/events");
        assertFalse(events.isEmpty(), "O1's events");
        events.forEach(event -> assertEquals(o1, event.get("orderId").asString()));
        JsonNode commands = ok(r1, "/api/query/orders/" + o1 + "/commands");
        assertFalse(commands.isEmpty(), "O1's commands");
    }

    /** AC-3, design D4: an all-accounts reader keeps today's empty array for an unknown order. */
    @Test
    void allAccountsReaderKeepsEmptyArrayForUnknownOrder() throws Exception {
        String unknown = "NOPE-" + run;
        for (String suffix : List.of("/events", "/commands")) {
            JsonNode body = ok(ra, "/api/query/orders/" + unknown + suffix);
            assertTrue(body.isArray() && body.isEmpty(), suffix + ": " + body);
        }
        assertEquals(404, get(ra, "/api/query/orders/" + unknown).getResponse().getStatus());
    }

    /** AC-4 */
    @Test
    void restrictedReaderSeesOnlyEntitledExecutions() throws Exception {
        assertEquals(List.of(execId(o1)), execIds(ok(r1, "/api/query/executions")), "projection");
        assertEquals(List.of(), execIds(ok(r1, "/api/query/executions?account=" + a2)), "projection, A2 filter");

        JsonNode page = ok(r1, "/api/query/executions/search?size=500");
        assertEquals(List.of(execId(o1)), execIds(page.get("content")), "stored fills");
        assertEquals(1, page.get("page").get("totalElements").asLong());
    }

    /** SPEC-0175 AC-1: a list of values narrows what the reader may see and never widens it. */
    @Test
    void aListOfStatesIsIntersectedWithEntitlement() throws Exception {
        JsonNode open = ok(r1, "/api/query/search?state__in=NEW,UNACK,LIVE");
        assertEquals(List.of(o1), orderIds(open), "not O2, which is live as well");
        assertEquals(1, open.get("page").get("totalElements").asLong());
        assertEquals(List.of(), orderIds(ok(r1, "/api/query/search?state__in=NEW,UNACK")));
    }

    /** SPEC-0173 AC-8: a bound on the id narrows what the reader may see and never widens it. */
    @Test
    void readingOnByIdStaysWithinTheEntitlement() throws Exception {
        String own = createLiveOrder(null, a1); // newer than O1 and O2
        assertEquals(201, postFill(execId(own), own, "10", null));
        awaitUntil(() -> executionCount(own) == 1, "the new order's fill stored");

        JsonNode newest = ok(r1, "/api/query/search?size=1");
        assertEquals(List.of(own), orderIds(newest));
        JsonNode older = ok(r1, "/api/query/search?id__lt=" + newest.get("content").get(0).get("id").asLong());
        assertEquals(List.of(o1), orderIds(older), "not O2, which is older as well");
        assertEquals(1, older.get("page").get("totalElements").asLong());

        JsonNode newestFill = ok(r1, "/api/query/executions/search?size=1");
        assertEquals(List.of(execId(own)), execIds(newestFill.get("content")));
        JsonNode olderFills = ok(r1, "/api/query/executions/search?id__lt="
                + newestFill.get("content").get(0).get("id").asLong());
        assertEquals(List.of(execId(o1)), execIds(olderFills.get("content")));
        assertEquals(1, olderFills.get("page").get("totalElements").asLong());
    }

    /** AC-5 */
    @Test
    void allAccountsAndNoEntitlementReaders() throws Exception {
        JsonNode orders = ok(ra, "/api/query/search?size=500");
        assertTrue(orderIds(orders).containsAll(List.of(o1, o2)), "RA sees O1 and O2");
        assertEquals(Set.of(o1, o2), new TreeSet<>(orderIds(ok(ra, "/api/query/search?account__like=-" + run))));
        JsonNode fills = ok(ra, "/api/query/executions/search?size=500");
        assertTrue(execIds(fills.get("content")).containsAll(List.of(execId(o1), execId(o2))), "RA sees both fills");
        assertEquals(Set.of(execId(o1), execId(o2)),
                new TreeSet<>(execIds(ok(ra, "/api/query/executions/search?execId__like=" + run).get("content"))));

        JsonNode none = ok(r0, "/api/query/search");
        assertEquals(List.of(), orderIds(none));
        assertEquals(0, none.get("page").get("totalElements").asLong());
        JsonNode noFills = ok(r0, "/api/query/executions/search");
        assertEquals(List.of(), execIds(noFills.get("content")));
        assertEquals(0, noFills.get("page").get("totalElements").asLong());
        assertEquals(List.of(), execIds(ok(r0, "/api/query/executions")));
        assertEquals(404, get(r0, "/api/query/orders/" + o1).getResponse().getStatus());
    }

    private String execId(String orderId) {
        return "EX-" + run + "-" + orderId;
    }

    private MvcResult get(String bearer, String path) throws Exception {
        return secured.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                .header("Authorization", bearer)).andReturn();
    }

    private JsonNode ok(String bearer, String path) throws Exception {
        MvcResult result = get(bearer, path);
        assertEquals(200, result.getResponse().getStatus(), () -> path + ": " + body(result));
        return JSON.readTree(body(result));
    }

    private static String body(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> orderIds(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("content").forEach(order -> ids.add(order.get("orderId").asString()));
        return ids;
    }

    private static List<String> execIds(JsonNode array) {
        List<String> ids = new ArrayList<>();
        array.forEach(fill -> ids.add(fill.get("execId").asString()));
        return ids;
    }

    private static Set<String> keys(JsonNode node) {
        return new TreeSet<>(node.propertyNames());
    }
}

package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.omslab.core.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0103 AC-8: ten concurrent creates of 1,000 @ 100 (100,000 each) for one account with an open
 * exposure limit of 150,000 spend the exposure once: one is accepted, nine are refused naming the
 * open-exposure limit, and the stored orders add up to 100,000.
 */
class PreTradeLimitConcurrencyIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    private static final int CREATES = 10;

    @Autowired WebApplicationContext webApplicationContext;
    @Autowired JdbcTemplate jdbc;
    @Autowired OrderRepository orderRepository;

    @Test
    void concurrentCreatesSpendExposureOnce() throws Exception {
        String account = ReferenceDataFixtures.accountWithLimits(jdbc, "ACC-PTL-CC-" + UUID.randomUUID(),
                new BigDecimal("1000"), new BigDecimal("100000"), new BigDecimal("150000"), "USD");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(CREATES);
        List<Future<MockHttpServletResponse>> answers = new ArrayList<>();
        try {
            for (int i = 0; i < CREATES; i++) {
                String json = create(account);
                Callable<MockHttpServletResponse> post = () -> {
                    start.await();
                    return MockMvcBuilders.webAppContextSetup(webApplicationContext).build()
                            .perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(json))
                            .andReturn().getResponse();
                };
                // The worker thread sends as this thread's caller (all OMS roles, SPEC-0098).
                answers.add(pool.submit(new org.springframework.security.concurrent.DelegatingSecurityContextCallable<>(post)));
            }
            start.countDown();

            int accepted = 0;
            int refusedOnExposure = 0;
            for (Future<MockHttpServletResponse> answer : answers) {
                MockHttpServletResponse response = answer.get(60, TimeUnit.SECONDS);
                if (response.getStatus() == 201) {
                    accepted++;
                } else {
                    assertEquals(400, response.getStatus(), response.getContentAsString());
                    String message = JsonPath.read(response.getContentAsString(), "$.message");
                    assertTrue(message.contains("exceeds the maximum open exposure limit of 150000 USD"), message);
                    refusedOnExposure++;
                }
            }

            assertEquals(1, accepted, "exactly one create accepted");
            assertEquals(CREATES - 1, refusedOnExposure, "the others refused on open exposure");
            assertEquals(1, jdbc.queryForObject("select count(*) from orders where account = ?", Long.class, account));
            assertEquals(0, new BigDecimal("100000").compareTo(orderRepository.sumOpenExposure(account)));
        } finally {
            pool.shutdownNow();
        }
    }

    private static String create(String account) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"CMD-PTL-CC-" + UUID.randomUUID()
                + "\",\"order\":{\"sessionId\":\"SES-PTL-CC\",\"clOrdId\":\"CL-PTL-CC-" + UUID.randomUUID()
                + "\",\"account\":\"" + account + "\",\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\","
                + "\"orderQty\":1000,\"price\":100,\"timeInForce\":\"DAY\"}}";
    }
}

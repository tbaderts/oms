package org.example.omsui.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * SPEC-0072: the order entry form sends its orders under the configured session id, read from
 * /api/config; the market data key is not part of that configuration (AC-7).
 */
@SpringBootTest(properties = {
        "oms.ui.order-entry.session-id=DESK-7",
        "oms.ui.market-data.alpha-vantage.api-key=SECRET-KEY-XYZ",
        "oms.ui.auth.authority=http://idp.test/realms/oms",
        "oms.ui.auth.client-id=oms-ui-test"})
class ConfigControllerTest {

    @Autowired ConfigController controller;

    @Test
    void offersTheOrderEntrySessionId() {
        Map<String, Object> config = controller.getConfig();

        assertEquals(Map.of("sessionId", "DESK-7"), config.get("orderEntry"));
    }

    /**
     * SPEC-0097 AC-7: the SPA signs in against this issuer as this public client. SPEC-0130 AC-9: and
     * nothing more; the features it offers come from oms-core, so there is no roles claim to read.
     */
    @Test
    void offersTheSignInSettings() {
        assertEquals(Map.of("authority", "http://idp.test/realms/oms", "clientId", "oms-ui-test", "scope", "openid profile"),
                controller.getConfig().get("auth"));
    }

    @Test
    void configHasNoMarketDataKey() {
        assertFalse(controller.getConfig().toString().contains("SECRET-KEY-XYZ"));
    }
}

package org.example.common.contracts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * SPEC-0094 AC-9: the OpenAPI descriptions follow the expiry behaviour of SPEC-0089 and SPEC-0093.
 * {@code oms.expiry.gtc-max-days} is gone and GOOD_TILL_CANCEL is refused.
 */
class ContractDescriptionsTest {

    private static final String GTC_REFUSED = "GOOD_TILL_CANCEL is refused";

    @Test
    void expireTimeDescriptionHasNoGtcMaxDays() throws IOException {
        String query = contract("oms-query-api.yml");
        assertFalse(query.contains("gtc-max-days"), "oms-query-api.yml still mentions gtc-max-days");
    }

    @Test
    void timeInForceSaysGoodTillCancelRefused() throws IOException {
        String cmd = contract("oms-cmd-api.yml");
        // Every timeInForce property: allOf the shared enum, then its own description.
        Matcher m = Pattern.compile(
                        "\\n( +)timeInForce:\\n\\1  allOf:\\n\\1    - \\$ref: 'schema\\.yml#/components/schemas/TimeInForce'\\n\\1  description: ([^\\n]*)")
                .matcher(cmd);
        int found = 0;
        while (m.find()) {
            found++;
            assertTrue(m.group(2).contains(GTC_REFUSED), "timeInForce description says GTC is refused: " + m.group(2));
        }
        assertTrue(found >= 2, "the order's and the placement's timeInForce found (" + found + ")");
    }

    private static String contract(String name) throws IOException {
        try (InputStream in = ContractDescriptionsTest.class.getResourceAsStream(
                "/META-INF/oms-contracts/openapi/" + name)) {
            assertNotNull(in, name + " in the contracts jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}

package org.example.streaming.service;

import org.example.streaming.security.AccountEntitlement;

/**
 * Who a stream is for (SPEC-0105): the accounts it may see, which filter its live events, and its
 * bearer token, which its snapshot read sends to oms-core so the snapshot is filtered there.
 */
public record Subscriber(AccountEntitlement entitlement, String bearerToken) {

    @Override
    public String toString() {
        // Never the token.
        return "Subscriber[entitlement=" + entitlement + "]";
    }
}

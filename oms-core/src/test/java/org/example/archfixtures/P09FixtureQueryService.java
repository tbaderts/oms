package org.example.archfixtures;

import org.example.common.model.cmd.OrderCreateCmd;

/** SPEC-0109 fixture: a query service that uses a command model (P-09). */
public class P09FixtureQueryService {

    public String describe(OrderCreateCmd command) {
        return String.valueOf(command);
    }
}

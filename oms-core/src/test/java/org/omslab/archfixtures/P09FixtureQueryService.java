package org.omslab.archfixtures;

import org.omslab.common.model.cmd.OrderCreateCmd;

/** SPEC-0109 fixture: a query service that uses a command model (P-09). */
public class P09FixtureQueryService {

    public String describe(OrderCreateCmd command) {
        return String.valueOf(command);
    }
}

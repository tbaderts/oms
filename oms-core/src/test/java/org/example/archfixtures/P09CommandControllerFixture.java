package org.example.archfixtures;

import org.example.common.api.ExecuteApi;
import org.example.common.model.query.OrderDto;

/** SPEC-0109 fixture: a command controller that uses a query model (P-09). */
public abstract class P09CommandControllerFixture implements ExecuteApi {

    public abstract OrderDto lastOrder();
}

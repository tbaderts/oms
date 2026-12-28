package org.omslab.archfixtures;

import org.omslab.common.api.ExecuteApi;
import org.omslab.common.model.query.OrderDto;

/** SPEC-0109 fixture: a command controller that uses a query model (P-09). */
public abstract class P09CommandControllerFixture implements ExecuteApi {

    public abstract OrderDto lastOrder();
}

package org.omslab.archfixtures;

import org.omslab.common.api.SearchApi;
import org.omslab.core.service.OrderEventAppender;

/** SPEC-0109 fixture: a query controller that reaches the command path (P-09). */
public abstract class P09QueryControllerFixture implements SearchApi {

    OrderEventAppender orderEventAppender;
}

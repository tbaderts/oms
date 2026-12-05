package org.example.archfixtures;

import org.example.common.api.SearchApi;
import org.example.oms.service.OrderEventAppender;

/** SPEC-0109 fixture: a query controller that reaches the command path (P-09). */
public abstract class P09QueryControllerFixture implements SearchApi {

    OrderEventAppender orderEventAppender;
}

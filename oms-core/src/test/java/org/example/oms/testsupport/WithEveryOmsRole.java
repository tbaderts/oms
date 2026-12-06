package org.example.oms.testsupport;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.security.test.context.support.WithSecurityContext;

/**
 * Runs each test as a caller holding all four OMS roles (SPEC-0098) and entitled to every account
 * (SPEC-0105), for integration tests whose MockMvc has no security chain and that are not about
 * authorization. Not a token authentication, so no principal is recorded, as before roles existed.
 * Tests that prove authorization or entitlements send real tokens through the filter chain instead.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@WithSecurityContext(factory = EveryRoleCaller.class)
public @interface WithEveryOmsRole {
}

package org.example.common.util;

import java.security.SecureRandom;
import java.util.regex.Pattern;

import io.github.jaspeen.ulid.MonotonicULID;

/**
 * Issues order ids: 26-character ULIDs (Crockford base32, upper case, no prefix), SPEC-0087.
 *
 * <p>Ids from one instance are monotonic: each sorts after the one before it, even within the same
 * millisecond. Orders created before SPEC-0087 keep their {@code ORD-<uuid>} ids, so treat an order
 * id as an opaque string and never parse it.
 */
public final class OrderIds {

    /** The canonical ULID form. Legacy ids do not match it; it describes new ids only. */
    public static final Pattern ULID = Pattern.compile("^[0-9A-HJKMNP-TV-Z]{26}$");

    // Our own instance, not the library's public mutable MonotonicULID.DEFAULT.
    private static final MonotonicULID GENERATOR = new MonotonicULID(new SecureRandom());

    private OrderIds() {}

    /** The next order id. Thread-safe. */
    public static String next() {
        return GENERATOR.next().toString();
    }
}

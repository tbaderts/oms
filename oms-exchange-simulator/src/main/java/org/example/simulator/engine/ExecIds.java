package org.example.simulator.engine;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;

import io.github.jaspeen.ulid.ULID;

/**
 * The venue's execution ids (SPEC-0087): compact ULIDs that contain nothing of the order id.
 *
 * <p>They are deterministic (design D3). The time part is the transactTime of the new-order message. The random part
 * is taken from a SHA-256 hash of the order id and fill number. So if an order message is redelivered
 * after a restart, its fills repeat the same execIds, and the OMS drops them as duplicates on
 * {@code (orderId, execId)}, as it did with the former {@code orderId-Fn} ids.
 */
final class ExecIds {

    private ExecIds() {}

    /** The execId of fill {@code fillNumber} (1-based) of {@code orderId}; time 0 when the order has none. */
    static String of(String orderId, Instant orderTime, int fillNumber) {
        long time = orderTime != null ? orderTime.toEpochMilli() : 0L;
        byte[] hash = sha256(orderId + "-F" + fillNumber);
        return ULID.generate(time, Arrays.copyOf(hash, ULID.ENTROPY_LENGTH)).toString();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every JVM", e);
        }
    }
}

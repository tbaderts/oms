package org.example.common.model;

import java.io.Serializable;
import java.time.Instant;

/**
 * Something the OMS recorded about an order (SPEC-0094): an expiry, a refusal. Stored in the order's
 * {@code notices} jsonb list; never the client's {@code text}.
 *
 * @param type what it is about, a free code such as {@code EXPIRY} or {@code VENUE_REJECT}
 * @param severity how serious it is
 * @param text human-readable message, at most 255 characters
 * @param time when the OMS recorded it
 */
public record OrderNotice(String type, NoticeSeverity severity, String text, Instant time) implements Serializable {}

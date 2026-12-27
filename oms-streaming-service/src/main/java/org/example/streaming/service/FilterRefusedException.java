package org.example.streaming.service;

/**
 * A subscription's filter has a condition that the search and the live filter would not answer alike, or
 * not at all (SPEC-0170). The message names the condition and the reason, for the person who set the filter.
 */
public class FilterRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FilterRefusedException(String condition, String reason) {
        super("Filter not accepted: " + condition + ": " + reason);
    }
}

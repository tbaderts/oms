package org.example.streaming.service;

/**
 * This instance does not read the live topics yet (SPEC-0176): a subscriber would get a snapshot and then miss the
 * events published before the reading starts. The client is to subscribe again.
 */
public class NotReadingYetException extends RuntimeException {

    public NotReadingYetException() {
        super("The streaming service is starting. Try again in a few seconds.");
    }
}

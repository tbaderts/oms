package org.example.oms.service.eventlog;

/**
 * An {@code order_events} row was written by a newer build than this one reads (SPEC-0111): its
 * {@code schema_version} is above {@code CURRENT}. The row is refused, never decoded partially. The
 * message names both versions.
 */
public class UnsupportedEventSchemaVersionException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final int storedVersion;
    private final int currentVersion;

    public UnsupportedEventSchemaVersionException(int storedVersion, int currentVersion) {
        this("Event JSON", storedVersion, currentVersion);
    }

    public UnsupportedEventSchemaVersionException(String subject, int storedVersion, int currentVersion) {
        super(subject + " has schema version " + storedVersion + ", newer than this build reads (CURRENT "
                + currentVersion + ")");
        this.storedVersion = storedVersion;
        this.currentVersion = currentVersion;
    }

    public int storedVersion() {
        return storedVersion;
    }

    public int currentVersion() {
        return currentVersion;
    }
}

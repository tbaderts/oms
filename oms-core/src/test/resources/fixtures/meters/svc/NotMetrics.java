// SPEC-0133: fixture for SourceMetersTest. No Micrometer import, so its constants are not meters.
package fixture;

class NotMetrics {

    static final String PROPERTY = "oms.fixture.property";

    String key() {
        return System.getProperty("oms.fixture.other-property");
    }
}

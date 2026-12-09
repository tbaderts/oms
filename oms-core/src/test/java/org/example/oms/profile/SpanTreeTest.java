package org.example.oms.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** SPEC-0116 AC-2: a Tempo trace is parsed into a span tree, and the create's entry span found. */
class SpanTreeTest {

    static String fixture() throws IOException {
        try (InputStream in = SpanTreeTest.class.getResourceAsStream("/profile/create-trace.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void parsesTempoOtlpJson() throws IOException {
        SpanTree tree = SpanTree.parse(fixture());

        assertEquals(17, tree.spans().size());
        SpanTree.Span entry = tree.createEntry().orElseThrow();
        assertEquals("http post /api/command/execute", entry.name());
        assertEquals("oms-core", entry.service());
        assertEquals("SPAN_KIND_SERVER", entry.kind());
        assertEquals(88.645666, entry.durationMillis(), 1e-6);
        assertEquals(List.of("security filterchain before", "secured request", "security filterchain after"),
                entry.children().stream().map(SpanTree.Span::name).toList());
        SpanTree.Span validate = tree.find("task ValidateOrderTask").orElseThrow();
        SpanTree.Span price = validate.children().getFirst();
        assertEquals("http get", price.name());
        assertEquals("oms-price-service", price.children().getFirst().service(), "spans of another service stay in the tree");
    }

    @Test
    void acceptsTheBatchesSpelling() {
        String json = """
                {"batches":[{"resource":{"attributes":[{"key":"service.name","value":{"stringValue":"oms-core"}}]},
                  "instrumentationLibrarySpans":[{"spans":[
                    {"spanId":"a","name":"http post /api/command/execute","kind":"SPAN_KIND_SERVER",
                     "startTimeUnixNano":"1000000","endTimeUnixNano":"5000000"},
                    {"spanId":"b","parentSpanId":"a","name":"pipeline OrderCreationPipeline",
                     "startTimeUnixNano":"2000000","endTimeUnixNano":"3000000"}]}]}]}""";

        SpanTree tree = SpanTree.parse(json);

        assertEquals(4.0, tree.createEntry().orElseThrow().durationMillis(), 1e-9);
    }

    @Test
    void findsCreateEntrySpanAndSkipsOtherCommands() {
        String close = """
                {"trace":{"resourceSpans":[{"resource":{"attributes":[{"key":"service.name","value":{"stringValue":"oms-core"}}]},
                  "scopeSpans":[{"spans":[
                    {"spanId":"a","name":"http post /api/command/execute","kind":"SPAN_KIND_SERVER",
                     "startTimeUnixNano":"1000000","endTimeUnixNano":"5000000"},
                    {"spanId":"b","parentSpanId":"a","name":"pipeline OrderLifecyclePipeline",
                     "startTimeUnixNano":"2000000","endTimeUnixNano":"3000000"}]}]}]}}""";
        String query = """
                {"trace":{"resourceSpans":[{"resource":{"attributes":[{"key":"service.name","value":{"stringValue":"oms-core"}}]},
                  "scopeSpans":[{"spans":[
                    {"spanId":"a","name":"http get /api/query/orders/{orderId}","kind":"SPAN_KIND_SERVER",
                     "startTimeUnixNano":"1000000","endTimeUnixNano":"5000000"}]}]}]}}""";

        Optional<SpanTree.Span> closeEntry = SpanTree.parse(close).createEntry();
        Optional<SpanTree.Span> queryEntry = SpanTree.parse(query).createEntry();

        assertTrue(closeEntry.isEmpty(), "a close is not a create");
        assertTrue(queryEntry.isEmpty(), "a query is not a create");
        assertNotNull(SpanTree.parse(close).spans());
    }
}

package org.example.streaming.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.example.streaming.model.ObjectMetadata;
import org.junit.jupiter.api.Test;

class MetadataServiceTest {

    @Test
    void orderMetadataListsRejectReason() {
        ObjectMetadata.FieldMetadata field =
                new MetadataService().getOrderMetadata().getFields().stream()
                        .filter(f -> "rejectReason".equals(f.getName()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Order metadata has no rejectReason"));

        assertEquals("String", field.getDataType());
    }

    /** SPEC-0094 AC-8: the stream lists the notices, neither sortable nor filterable. */
    @Test
    void listsNotices() {
        ObjectMetadata.FieldMetadata field =
                new MetadataService().getOrderMetadata().getFields().stream()
                        .filter(f -> "notices".equals(f.getName()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Order metadata has no notices"));

        assertEquals("Notices", field.getDataType());
        assertFalse(field.isSortable());
        assertFalse(field.isFilterable());
    }

    /** SPEC-0041 AC-7: a fill is named by execId only; executionId was never populated. */
    @Test
    void executionMetadataHasNoExecutionId() {
        List<String> fields =
                new MetadataService().getExecutionMetadata().getFields().stream()
                        .map(ObjectMetadata.FieldMetadata::getName)
                        .toList();

        assertTrue(fields.contains("execId"), fields.toString());
        assertFalse(fields.contains("executionId"), fields.toString());
    }

    /** SPEC-0128 AC-8: subscribers can filter live fills on their root order. */
    @Test
    void executionRootOrderIdIsFilterable() {
        ObjectMetadata.FieldMetadata field =
                new MetadataService().getExecutionMetadata().getFields().stream()
                        .filter(f -> "rootOrderId".equals(f.getName()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Execution metadata has no rootOrderId"));

        assertEquals("String", field.getDataType());
        assertTrue(field.isFilterable());
    }

    /** SPEC-0170: a field is marked filterable exactly when a subscription can be filtered on it. */
    @Test
    void filterableMeansAStreamCanBeFilteredOnIt() {
        assertEquals(FilterFields.ORDERS.keySet(), filterable(new MetadataService().getOrderMetadata()));
        assertEquals(FilterFields.EXECUTIONS.keySet(), filterable(new MetadataService().getExecutionMetadata()));
    }

    private static Set<String> filterable(ObjectMetadata metadata) {
        return metadata.getFields().stream()
                .filter(ObjectMetadata.FieldMetadata::isFilterable)
                .map(ObjectMetadata.FieldMetadata::getName)
                .collect(Collectors.toSet());
    }
}

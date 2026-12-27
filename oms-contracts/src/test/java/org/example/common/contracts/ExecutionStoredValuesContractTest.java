package org.example.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

import org.apache.avro.Schema;
import org.apache.avro.SchemaCompatibility;
import org.apache.avro.SchemaCompatibility.SchemaCompatibilityType;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.example.common.model.msg.Execution;
import org.junit.jupiter.api.Test;

/**
 * The optional {@code stored} values of an execution record (SPEC-0170), and P-04 for the field:
 * records without it and readers that do not know it go on working.
 */
class ExecutionStoredValuesContractTest {

    private static final Schema CURRENT = Execution.getClassSchema();

    @Test
    void theStoredValuesAreOptional() {
        Schema.Field stored = CURRENT.getField("stored");

        assertNotNull(stored, "Execution has no field stored");
        assertNull(Execution.newBuilder().build().getStored());
        assertEquals(List.of("execType", "cumQty", "leavesQty", "avgPx"),
                stored.schema().getTypes().get(1).getFields().stream().map(Schema.Field::name).toList());
    }

    @Test
    void olderAndNewerRecordsCanBeRead() throws IOException {
        Schema before = Schema.createRecord(CURRENT.getName(), CURRENT.getDoc(), CURRENT.getNamespace(), false,
                CURRENT.getFields().stream()
                        .filter(f -> !f.name().equals("stored"))
                        .map(f -> new Schema.Field(f, f.schema()))
                        .toList());

        assertCompatible(CURRENT, before);
        assertCompatible(before, CURRENT);
        // An older record, read with the current schema: nothing is stored apart from it.
        Execution old = Execution.newBuilder().setExecId("E-1").setExecType("H").setCumQty(new BigDecimal("4.00000000")).build();
        Execution read = new SpecificDatumReader<Execution>(before, CURRENT)
                .read(null, DecoderFactory.get().binaryDecoder(bytes(old, before), null));
        assertEquals("H", read.getExecType());
        assertNull(read.getStored());
    }

    private static byte[] bytes(Execution execution, Schema schema) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        var encoder = EncoderFactory.get().binaryEncoder(out, null);
        new SpecificDatumWriter<Execution>(schema, execution.getSpecificData()).write(execution, encoder);
        encoder.flush();
        return out.toByteArray();
    }

    private static void assertCompatible(Schema reader, Schema writer) {
        var result = SchemaCompatibility.checkReaderWriterCompatibility(reader, writer);
        assertEquals(SchemaCompatibilityType.COMPATIBLE, result.getType(), result::getDescription);
    }
}

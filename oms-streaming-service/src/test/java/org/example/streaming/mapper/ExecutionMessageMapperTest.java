package org.example.streaming.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.SecurityIDSource;
import org.example.common.model.msg.StoredExecutionValues;
import org.example.streaming.model.ExecutionDto;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** SPEC-0071 AC-3: a live fill comes from the Execution record on oms_executions. */
class ExecutionMessageMapperTest {

    /**
     * The default columns of the executions blotter, as oms-core's Execution metamodel lists them
     * (MetamodelServiceTest pins that list).
     */
    private static final List<String> BLOTTER_DEFAULT_COLUMNS = List.of(
            "execId", "orderId", "symbol", "execType", "lastQty", "lastPx", "lastMkt",
            "cumQty", "leavesQty", "avgPx", "transactTime");

    private final ExecutionMessageMapper mapper = new ExecutionMessageMapper();

    @Test
    void mapsTheFillAsTheVenueReportedIt() {
        ExecutionDto dto = mapper.toExecutionDto(fill());

        assertEquals("ORD-1-F1", dto.getExecId());
        assertEquals("ORD-1", dto.getOrderId());
        assertEquals("AAPL", dto.getSymbol());
        assertEquals("US0378331005", dto.getSecurityId());
        assertEquals(0, new BigDecimal("60").compareTo(dto.getLastQty()));
        assertEquals(0, new BigDecimal("11").compareTo(dto.getLastPx()));
        assertEquals(0, new BigDecimal("100").compareTo(dto.getCumQty()));
        assertEquals(0, BigDecimal.ZERO.compareTo(dto.getLeavesQty()));
        assertEquals(0, new BigDecimal("10.6").compareTo(dto.getAvgPx()));
        assertEquals("F", dto.getExecType());
        assertEquals("XSIM", dto.getLastMkt());
        assertEquals("A", dto.getLastCapacity());
        assertEquals(Instant.parse("2026-11-03T10:00:00Z"), dto.getTransactTime());
        assertEquals(4L, dto.getOrderVersion());
        assertEquals(4L, dto.getSequenceNumber());
    }

    /**
     * The status a live filter sees, as the execution search reports it (SPEC-0030 D10): a record naming
     * itself in execRefId is an execution taken off, H busted and G corrected; a G record naming another
     * execution is the correcting one, which counts like a fill.
     */
    @Test
    void statusFollowsExecRefId() {
        Execution trade = fill();
        assertEquals("APPLIED", mapper.toExecutionDto(trade).getStatus(), "a fill");
        trade.setExecType("H");
        trade.setExecRefId(trade.getExecId());
        assertEquals("BUSTED", mapper.toExecutionDto(trade).getStatus(), "a bust or whack");
        trade.setExecType("G");
        assertEquals("CORRECTED", mapper.toExecutionDto(trade).getStatus(), "the execution corrected");
        trade.setExecRefId("ORD-1-F0");
        assertEquals("APPLIED", mapper.toExecutionDto(trade).getStatus(), "the correcting execution");
        trade.setExecRefId(null);
        assertEquals("CORRECTED", mapper.toExecutionDto(trade).getStatus(), "G without execRefId, from before SPEC-0030");
    }

    /**
     * SPEC-0170 AC-6: a bust shows H and the order's new quantities; the values its row was stored with
     * are kept for the filter and not sent to the UI.
     */
    @Test
    void keepsTheStoredValuesOfABustForTheFilter() {
        Execution bust = fill();
        bust.setExecType("H");
        bust.setExecRefId(bust.getExecId());
        bust.setCumQty(new BigDecimal("40.00000000"));
        bust.setStored(new StoredExecutionValues("F", new BigDecimal("100.00000000"), new BigDecimal("0E-8"), null));

        ExecutionDto dto = mapper.toExecutionDto(bust);

        assertEquals("H", dto.getExecType());
        assertEquals(new BigDecimal("40.00000000"), dto.getCumQty());
        assertEquals(new ExecutionDto.Stored("F", new BigDecimal("100.00000000"), new BigDecimal("0E-8"), null), dto.getStored());
        assertNull(mapper.toExecutionDto(fill()).getStored());
        assertFalse(JsonMapper.builder().build().valueToTree(dto).has("stored"));
    }

    /**
     * SPEC-0105 AC-7: the record's account is kept on the DTO to filter live fills by the
     * subscriber's entitlement, and is not sent to the UI (the wire shape stays as SPEC-0071 set it).
     */
    @Test
    void mapsAccountForFilteringButNotOnTheWire() {
        Execution record = fill();
        record.setAccount("A1");

        ExecutionDto dto = mapper.toExecutionDto(record);

        assertEquals("A1", dto.getAccount());
        JsonNode json = JsonMapper.builder().build().valueToTree(dto);
        assertTrue(!json.has("account"), "account is not on the wire: " + json);
    }

    /** In streaming mode too, every default column of the blotter has data (SPEC-0041 AC-7). */
    @Test
    void executionDtoCarriesAllBlotterDefaultColumns() {
        JsonNode json = JsonMapper.builder().build().valueToTree(mapper.toExecutionDto(fill()));

        for (String column : BLOTTER_DEFAULT_COLUMNS) {
            assertTrue(json.hasNonNull(column), column + " missing from " + json);
        }
    }

    /** SPEC-0128 AC-8: the fill's root order is on the wire, so an order's detail can follow its tree. */
    @Test
    void carriesRootOrderId() {
        Execution record = fill();
        record.setOrderId("ORD-1-C1");
        record.setRootOrderId("ORD-1");

        ExecutionDto dto = mapper.toExecutionDto(record);

        assertEquals("ORD-1", dto.getRootOrderId());
        JsonNode json = JsonMapper.builder().build().valueToTree(dto);
        assertEquals("ORD-1", json.path("rootOrderId").asString(), "rootOrderId is on the wire: " + json);
    }

    private static Execution fill() {
        return Execution.newBuilder()
                .setExecId("ORD-1-F1")
                .setOrderId("ORD-1")
                .setRootOrderId("ORD-1")
                .setSymbol("AAPL")
                .setSecurityId("US0378331005")
                .setSecurityIdSource(SecurityIDSource.ISIN)
                .setLastQty(new BigDecimal("60.00000000"))
                .setLastPx(new BigDecimal("11.00000000"))
                .setCumQty(new BigDecimal("100.00000000"))
                .setLeavesQty(new BigDecimal("0E-8"))
                .setAvgPx(new BigDecimal("10.60000000"))
                .setExecType("F")
                .setLastMkt("XSIM")
                .setLastCapacity("A")
                .setTransactTime(Instant.parse("2026-11-03T10:00:00Z"))
                .setOrderVersion(4L)
                .build();
    }
}

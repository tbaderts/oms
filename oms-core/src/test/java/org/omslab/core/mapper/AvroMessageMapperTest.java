package org.omslab.core.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Instant;

import org.apache.avro.io.DatumReader;
import org.apache.avro.io.DatumWriter;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.omslab.common.model.Execution;
import org.omslab.common.model.OrdType;
import org.omslab.common.model.Order;
import org.omslab.common.model.SecurityIdSource;
import org.omslab.common.model.Side;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.service.AppendedEvent;
import org.junit.jupiter.api.Test;

/**
 * Round-trips the published messages through actual Avro encoding.
 *
 * <p>Mapper unit tests that stop at the builder would not have caught either bug these cover: a
 * field missing from the schema simply never appears, and a decimal whose scale exceeds the
 * contract's only fails when it is encoded.
 */
class AvroMessageMapperTest {

    private final OrderMessageMapper orderMessageMapper = new OrderMessageMapper();
    private final ExecutionMessageMapper executionMessageMapper = new ExecutionMessageMapper();

    @Test
    void orderMessage_carriesFillProgressThroughEncoding() throws Exception {
        Order order =
                Order.builder()
                        .orderId("ORD-1")
                        .rootOrderId("ORD-1")
                        .symbol("AAPL")
                        .side(Side.BUY)
                        .ordType(OrdType.LIMIT)
                        .state(State.LIVE)
                        .orderQty(new BigDecimal("10.00"))
                        .cumQty(new BigDecimal("4.0000"))
                        .leavesQty(new BigDecimal("6.0000"))
                        .build();

        OrderMessage decoded = roundTrip(orderMessageMapper.toOrderMessage(order, new AppendedEvent(903L, 3L)));

        assertEquals(0, new BigDecimal("4.0000").compareTo(decoded.getCumQty()));
        assertEquals(0, new BigDecimal("6.0000").compareTo(decoded.getLeavesQty()));
        assertEquals(3L, decoded.getVersion());
        assertEquals(903L, decoded.getEventId());
        assertEquals("LIVE", decoded.getState().name());
    }

    @Test
    void executionMessage_carriesTheFillAndTheResultingPosition() throws Exception {
        Instant transactTime = Instant.parse("2026-08-17T09:30:00Z");
        Execution execution =
                Execution.builder()
                        .execId("EX-1")
                        .orderId("ORD-1")
                        .lastQty(new BigDecimal("4.0000"))
                        .lastPx(new BigDecimal("101.2500"))
                        .cumQty(new BigDecimal("4.0000"))
                        .leavesQty(new BigDecimal("6.0000"))
                        .execType("F")
                        .lastMkt("XNAS")
                        .transactTime(transactTime)
                        .build();

        Order order = Order.builder().orderId("ORD-1").rootOrderId("ROOT-1").build();

        var decoded = roundTrip(executionMessageMapper.toExecutionMessage(execution, order, new AppendedEvent(905L, 5L)));

        assertEquals("EX-1", decoded.getExecId());
        assertEquals("ROOT-1", decoded.getRootOrderId());
        assertEquals(5L, decoded.getOrderVersion());
        assertEquals(905L, decoded.getEventId());
        assertEquals("ORD-1", decoded.getOrderId());
        assertEquals(0, new BigDecimal("4.0000").compareTo(decoded.getLastQty()));
        assertEquals(0, new BigDecimal("101.2500").compareTo(decoded.getLastPx()));
        assertEquals(0, new BigDecimal("4.0000").compareTo(decoded.getCumQty()));
        assertEquals(0, new BigDecimal("6.0000").compareTo(decoded.getLeavesQty()));
        assertEquals("F", decoded.getExecType());
        assertEquals("XNAS", decoded.getLastMkt());
        assertEquals(transactTime, decoded.getTransactTime());

        // avgPx is declared on the contract but oms-core does not compute it yet.
        assertNull(decoded.getAvgPx());
    }

    /**
     * Outbox rows staged before SPEC-0019 carry no order payload; their execution still publishes,
     * with the order id as its root.
     */
    @Test
    void executionMessage_withoutOrder_usesTheOrderIdAsRoot() throws Exception {
        Execution execution = Execution.builder().execId("EX-2").orderId("ORD-2").build();

        var decoded = roundTrip(executionMessageMapper.toExecutionMessage(execution, null, new AppendedEvent(903L, 3L)));

        assertEquals("ORD-2", decoded.getRootOrderId());
        assertEquals(3L, decoded.getOrderVersion());
    }

    /** SPEC-0069 AC-1: the record on oms_executions carries the instrument the fill reported. */
    @Test
    void executionMessageCarriesInstrument() throws Exception {
        Execution execution = Execution.builder().execId("EX-3").orderId("ORD-3")
                .symbol("MSFT").securityId("US5949181045").securityIdSource(SecurityIdSource.ISIN).build();

        var decoded = roundTrip(executionMessageMapper.toExecutionMessage(execution, null, new AppendedEvent(902L, 2L)));

        assertEquals("MSFT", decoded.getSymbol());
        assertEquals("US5949181045", decoded.getSecurityId());
        assertEquals(org.omslab.common.model.msg.SecurityIDSource.ISIN, decoded.getSecurityIdSource());

        var bare = roundTrip(executionMessageMapper.toExecutionMessage(
                Execution.builder().execId("EX-4").orderId("ORD-3").symbol("MSFT").build(), null, new AppendedEvent(903L, 3L)));
        assertNull(bare.getSecurityIdSource(), "no source without one");
    }

    /**
     * Fractional quantities must survive encoding: every price and quantity is decimal(18,8)
     * (SPEC-0039), and a value with more decimals than the schema throws rather than rounding.
     */
    @Test
    void fractionalQuantities_surviveEncodingAtTheContractScale() throws Exception {
        Order order =
                Order.builder()
                        .orderId("ORD-FX")
                        .rootOrderId("ORD-FX")
                        .cumQty(new BigDecimal("0.1234"))
                        .leavesQty(new BigDecimal("0.8766"))
                        .build();

        OrderMessage decoded = roundTrip(orderMessageMapper.toOrderMessage(order, new AppendedEvent(901L, 1L)));

        assertEquals(0, new BigDecimal("0.1234").compareTo(decoded.getCumQty()));
        assertEquals(0, new BigDecimal("0.8766").compareTo(decoded.getLeavesQty()));
    }

    @Test
    void unfilledOrder_encodesNullQuantitiesRatherThanFailing() throws Exception {
        Order order = Order.builder().orderId("ORD-NEW").rootOrderId("ORD-NEW").build();

        OrderMessage decoded = roundTrip(orderMessageMapper.toOrderMessage(order, new AppendedEvent(901L, 1L)));

        assertNotNull(decoded);
        assertNull(decoded.getCumQty());
        assertNull(decoded.getLeavesQty());
    }

    @SuppressWarnings("unchecked")
    private <T extends org.apache.avro.specific.SpecificRecord> T roundTrip(T record)
            throws Exception {
        DatumWriter<T> writer = new SpecificDatumWriter<>(record.getSchema());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        var encoder = EncoderFactory.get().binaryEncoder(out, null);
        writer.write(record, encoder);
        encoder.flush();

        DatumReader<T> reader = new SpecificDatumReader<>(record.getSchema());
        return reader.read(
                null, DecoderFactory.get().binaryDecoder(out.toByteArray(), null));
    }
}

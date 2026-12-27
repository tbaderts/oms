package org.example.streaming.service;

import java.util.List;
import java.util.Map;

import org.example.streaming.model.ObjectMetadata;
import org.example.streaming.model.ObjectMetadata.FieldMetadata;
import org.springframework.stereotype.Service;

/**
 * Service for providing metadata about domain objects.
 * 
 * <p>Describes available fields, data types, and filtering capabilities
 * for the Trade Blotter UI to build dynamic filter interfaces.
 */
@Service
public class MetadataService {

    /**
     * Returns metadata for Order objects.
     */
    public ObjectMetadata getOrderMetadata() {
        return ObjectMetadata.builder()
                .objectType("Order")
                .fields(List.of(
                        field(FilterFields.ORDERS, "orderId", "String", "Unique order identifier", true),
                        field(FilterFields.ORDERS, "clOrdId", "String", "Client Order ID (FIX Tag 11)", true),
                        field(FilterFields.ORDERS, "parentOrderId", "String", "Parent order ID for child orders", true),
                        field(FilterFields.ORDERS, "rootOrderId", "String", "Root order ID for order hierarchy", true),
                        field(FilterFields.ORDERS, "account", "String", "Trading account", true),
                        field(FilterFields.ORDERS, "symbol", "String", "Security symbol", true),
                        field(FilterFields.ORDERS, "side", "Enum", "Order side: BUY, SELL, SELL_SHORT", true),
                        field(FilterFields.ORDERS, "ordType", "Enum", "Order type: MARKET, LIMIT, STOP", true),
                        field(FilterFields.ORDERS, "state", "Enum", "Order state: NEW, LIVE, FILLED, CXL, REJ", true),
                        field(FilterFields.ORDERS, "cancelState", "Enum", "Cancel state: CXL, PCXL, PMOD, REJ", true),
                        field(FilterFields.ORDERS, "orderQty", "Decimal", "Order quantity", true),
                        field(FilterFields.ORDERS, "cashOrderQty", "Decimal", "Cash quantity ordered", true),
                        field(FilterFields.ORDERS, "cumQty", "Decimal", "Cumulative filled quantity", true),
                        field(FilterFields.ORDERS, "leavesQty", "Decimal", "Remaining quantity", true),
                        field(FilterFields.ORDERS, "price", "Decimal", "Limit price", true),
                        field(FilterFields.ORDERS, "avgPx", "Decimal", "Average execution price", true),
                        field(FilterFields.ORDERS, "stopPx", "Decimal", "Stop price", true),
                        field(FilterFields.ORDERS, "timeInForce", "Enum", "Time in force: DAY, GTC, IOC, FOK", true),
                        field(FilterFields.ORDERS, "securityId", "String", "Security identifier", true),
                        field(FilterFields.ORDERS, "securityType", "Enum", "Security type: CS, OPT, FUT", true),
                        field(FilterFields.ORDERS, "exDestination", "String", "Execution destination", true),
                        field(FilterFields.ORDERS, "text", "String", "Free text field", false),
                        field(FilterFields.ORDERS, "rejectReason", "String", "Latest reason the venue refused the order or a cancel request", false),
                        field(FilterFields.ORDERS, "notices", "Notices", "What the OMS recorded about the order: expiries and refusals (SPEC-0094)", false),
                        field(FilterFields.ORDERS, "sendingTime", "Timestamp", "Order sending time", true),
                        field(FilterFields.ORDERS, "transactTime", "Timestamp", "Last transaction time", true),
                        field(FilterFields.ORDERS, "expireTime", "Timestamp", "Order expiration time", true)
                ))
                .build();
    }

    /**
     * Returns metadata for Execution objects.
     */
    public ObjectMetadata getExecutionMetadata() {
        return ObjectMetadata.builder()
                .objectType("Execution")
                .fields(List.of(
                        field(FilterFields.EXECUTIONS, "execId", "String", "Execution ID", true),
                        field(FilterFields.EXECUTIONS, "orderId", "String", "Associated order ID", true),
                        field(FilterFields.EXECUTIONS, "rootOrderId", "String", "Root order ID for order hierarchy", true),
                        field(FilterFields.EXECUTIONS, "symbol", "String", "Security symbol", true),
                        field(FilterFields.EXECUTIONS, "securityId", "String", "Security identifier", true),
                        field(FilterFields.EXECUTIONS, "status", "Enum", "Whether the fill counts: APPLIED, BUSTED, CORRECTED", true),
                        field(FilterFields.EXECUTIONS, "execType", "Enum", "Execution type: NEW, FILL, PARTIAL", true),
                        field(FilterFields.EXECUTIONS, "lastQty", "Decimal", "Last fill quantity", true),
                        field(FilterFields.EXECUTIONS, "lastPx", "Decimal", "Last fill price", true),
                        field(FilterFields.EXECUTIONS, "cumQty", "Decimal", "Cumulative quantity", true),
                        field(FilterFields.EXECUTIONS, "avgPx", "Decimal", "Average price", true),
                        field(FilterFields.EXECUTIONS, "leavesQty", "Decimal", "Remaining quantity", true),
                        field(FilterFields.EXECUTIONS, "lastMkt", "String", "Last market", true),
                        field(FilterFields.EXECUTIONS, "lastCapacity", "String", "Last capacity", false),
                        field(FilterFields.EXECUTIONS, "transactTime", "Timestamp", "Transaction time", true),
                        field(FilterFields.EXECUTIONS, "creationDate", "Timestamp", "Creation date", true)
                ))
                .build();
    }

    /**
     * Returns metadata for all supported object types.
     */
    public List<ObjectMetadata> getAllMetadata() {
        return List.of(getOrderMetadata(), getExecutionMetadata());
    }

    /** A field is filterable when a subscription can be filtered on it (SPEC-0170). */
    private static FieldMetadata field(Map<String, ?> filterFields, String name, String dataType, String description,
                                boolean sortable) {
        return FieldMetadata.builder()
                .name(name)
                .dataType(dataType)
                .description(description)
                .filterable(filterFields.containsKey(name))
                .sortable(sortable)
                .build();
    }
}

package org.omslab.common.model;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.apache.commons.lang3.builder.ReflectionToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import org.hibernate.Hibernate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;
import lombok.extern.jackson.Jacksonized;

@Entity
@Table(
    name = "orders",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uq_orders_session_cl_ord_id",
            columnNames = {"session_id", "cl_ord_id"}),
        @UniqueConstraint(
            name = "uq_orders_order_id",
            columnNames = {"order_id"})
    })
@SuperBuilder(toBuilder = true)
@NoArgsConstructor
@Getter
@Jacksonized
@JsonIgnoreProperties(ignoreUnknown = true)
public class Order implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "order_sequence")
    @SequenceGenerator(name = "order_sequence", sequenceName = "order_seq", allocationSize = 50)
    private Long id;

    private String orderId;
    private String parentOrderId;
    private String rootOrderId;

    /**
     * The order's version: the version of its latest event in {@code order_events}, 0 before the
     * first (SPEC-0027). What refers to it calls it {@code orderVersion} (SPEC-0190).
     *
     * <p>Set only by {@code OrderEventAppender}, which takes the next version from here and appends
     * the event in the same transaction. That is also the optimistic lock: two writers that read the
     * same version both try to append the next one, and the event log's unique
     * {@code (order_id, version)} lets only one commit, so concurrent read-modify-write of the fill
     * quantities fails loudly instead of losing one of them. Every write of an order must therefore
     * append an event.
     */
    @Setter
    @Column(nullable = false)
    private long version;

    private String sessionId;
    private String clOrdId;
    private Instant sendingTime;
    private String account;
    private String origClOrdId;

    @Enumerated(EnumType.STRING)
    private ExecInst execInst;

    @Enumerated(EnumType.STRING)
    private HandlInst handlInst;

    @Enumerated(EnumType.STRING)
    private SecurityIdSource securityIdSource;

    @Enumerated(EnumType.STRING)
    private Leg leg;

    private BigDecimal orderQty;
    private BigDecimal cashOrderQty;
    private BigDecimal placeQty;    // How much of the order quantity is placed in the market
    private BigDecimal cumQty;      // Currently executed quantity for chain of orders
    private BigDecimal leavesQty;   // Quantity open for further execution
    private BigDecimal allocQty;    // Quantity allocated to client

    /**
     * Fill-weighted average price of the order's applied fills; for a client order, of its market
     * orders' fills (SPEC-0022). Null before the first fill.
     */
    @Column(name = "avg_px")
    private BigDecimal avgPx;

    /** The product of two {@code NUMERIC(18,8)} values is exact at this scale (SPEC-0143). */
    public static final int NOTIONAL_SCALE = 16;

    /**
     * Sum of lastQty × lastPx over the order's applied fills; for a client order, over its market
     * orders' fills. {@link #avgPx} is this divided by {@link #cumQty}. Not published: in no
     * message and no API model. It does show in an event's field-level {@code changes} (SPEC-0143).
     */
    @Builder.Default
    @Column(nullable = false, precision = 38, scale = NOTIONAL_SCALE)
    private BigDecimal notional = BigDecimal.ZERO.setScale(NOTIONAL_SCALE);

    /** The order quantity a pending replace asks for (cancelState PMOD); null otherwise (SPEC-0023). */
    @Column(name = "pending_order_qty")
    private BigDecimal pendingOrderQty;

    /** The price a pending replace asks for (cancelState PMOD); null otherwise (SPEC-0023). */
    @Column(name = "pending_price")
    private BigDecimal pendingPrice;

    /**
     * The price-service last that valued a MARKET order at creation, for the pre-trade limits
     * (SPEC-0103); null for every other order and for MARKET orders created before SPEC-0103.
     */
    @Column(name = "reference_px")
    private BigDecimal referencePx;

    @Enumerated(EnumType.STRING)
    private PositionEffect positionEffect;

    private String securityDesc;

    @Enumerated(EnumType.STRING)
    private SecurityType securityType;

    private String maturityMonthYear;
    private BigDecimal strikePrice;

    @Enumerated(EnumType.STRING)
    private PriceType priceType;

    private Integer putOrCall;
    private String underlyingSecurityType;

    @Enumerated(EnumType.STRING)
    private OrdType ordType;

    private BigDecimal price;
    private BigDecimal stopPx;
    private String securityId;

    @Enumerated(EnumType.STRING)
    private Side side;

    private String symbol;

    @Enumerated(EnumType.STRING)
    private TimeInForce timeInForce;

    private Instant transactTime;
    private String exDestination;
    private String settlCurrency;
    private Instant expireTime;
    private String securityExchange;
    private String text;
    /** The venue's latest reason for refusing the order or a cancel request; {@code text} is the client's. */
    private String rejectReason;

    /**
     * What the OMS recorded about the order, oldest first: expiries and refusals (SPEC-0094). Only
     * ever appended, through {@code OrderNotices}; null or empty means none. Never the client's text.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private List<OrderNotice> notices;

    /*
     * SLA checkpoints, on the OMS clock. Named after the FIX TrdRegTimestamps model (tag 770) so a
     * future FIX gateway can emit the group directly.
     *
     * None of the timestamps above can serve this purpose: transactTime is rewritten on every
     * business event, and sendingTime is the counterparty's clock. Only deltas between two of these
     * four are valid SLA arithmetic.
     *
     * @see org.omslab.core.service.sla.OrderSlaRecorder
     */

    /** FIX 770=2 (TimeIn). Message crossed the OMS boundary. Written once, never updated. */
    private Instant orderReceivedTime;

    /** Validation complete, responsibility assumed, client ack emitted. {@link Leg#CLI} only. */
    private Instant ackTime;

    /** FIX 770=3 (TimeOut). Released downstream to broker/venue. {@link Leg#MKT} only. */
    private Instant marketSendTime;

    /**
     * FIX 770=4 (BrokerReceipt). Downstream ack observed at the OMS boundary. {@link Leg#MKT} only.
     *
     * <p>Named for what we can actually observe. It is not the moment the order reached the book —
     * that happens on the venue's clock, which we never see.
     */
    private Instant marketAckTime;

    @Enumerated(EnumType.STRING)
    @Setter
    private State state;

    @Enumerated(EnumType.STRING)
    @Setter
    private CancelState cancelState;

    @Override
    public final boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (other == null || Hibernate.getClass(this) != Hibernate.getClass(other)) {
            return false;
        }
        Order that = (Order) other;
        return id != null && id.equals(that.id);
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }

    @Override
    public String toString() {
        return ReflectionToStringBuilder.toString(this, ToStringStyle.JSON_STYLE);
    }
}

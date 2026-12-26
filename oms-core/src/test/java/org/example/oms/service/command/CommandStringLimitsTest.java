package org.example.oms.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.Order;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.Side;
import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;

import jakarta.validation.Validation;
import jakarta.validation.Validator;

/** SPEC-0150: the lengths of the command API's contract, checked on a command that did not come over REST. */
class CommandStringLimitsTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private final CommandStringLimits limits = new CommandStringLimits(VALIDATOR);

    /** AC-10: the same field and the same limit as the 400 of the REST path, which binds through this adapter. */
    @Test
    void theKafkaReasonNamesTheFieldAndLimitRestReports() {
        OrderCreateCmd create = create("C".repeat(256));
        BeanPropertyBindingResult rest = new BeanPropertyBindingResult(create, "command");
        new SpringValidatorAdapter(VALIDATOR).validate(create, rest);
        assertThat(rest.getFieldErrors()).as("what REST reports").hasSize(1);
        var error = rest.getFieldErrors().getFirst();

        String kafka = limits.violations(create).orElseThrow();

        assertThat(kafka).isEqualTo(error.getField() + ": " + error.getDefaultMessage());
        assertThat(kafka).contains("order.clOrdId").contains("255");
        assertThat(kafka).as("never the value").doesNotContain("CCC");
    }

    @Test
    void everyOverLongStringIsNamedInAStableOrder() {
        OrderCreateCmd create = create("C".repeat(256)).commandId("I".repeat(256));
        create.getOrder().text("T".repeat(256));

        assertThat(limits.violations(create).orElseThrow())
                .matches("commandId: .*255.*; order\\.clOrdId: .*255.*; order\\.text: .*255.*");
    }

    /** A Kafka command is refused for its lengths only: it is applied today without what REST requires. */
    @Test
    void otherConstraintsAreNotReported() {
        OrderCreateCmd incomplete = create("");
        incomplete.getOrder().sessionId(null).orderQty(new BigDecimal("0.123456789"));
        assertThat(VALIDATOR.validate(incomplete)).as("REST refuses it").hasSizeGreaterThan(2);

        assertThat(limits.violations(incomplete)).isEmpty();
        assertThat(limits.violations(new ExecutionCreateCmd())).isEmpty();
    }

    /** The free text of a lifecycle command is cut where it is stored (FR-011): it must not stop the order. */
    @Test
    void theTextOfALifecycleCommandIsNoViolation() {
        var reject = new org.example.common.model.cmd.OrderRejectCmd().type("OrderRejectCmd").commandId("C-1").orderId("O-1").text("t".repeat(300));
        assertThat(limits.violations(reject)).isEmpty();

        reject.setOrderId("O".repeat(256));
        assertThat(limits.violations(reject).orElseThrow()).startsWith("orderId: ").doesNotContain("text");
    }

    @Test
    void aStringAtItsLimitIsNoViolation() {
        assertThat(limits.violations(create("C".repeat(255)))).isEmpty();
    }

    private static OrderCreateCmd create(String clOrdId) {
        return new OrderCreateCmd().type("OrderCreateCmd").order(new Order()
                .sessionId("S1")
                .clOrdId(clOrdId)
                .account("A1")
                .symbol("AAPL")
                .side(Side.BUY)
                .ordType(OrdType.LIMIT)
                .orderQty(BigDecimal.ONE)
                .price(BigDecimal.ONE));
    }
}

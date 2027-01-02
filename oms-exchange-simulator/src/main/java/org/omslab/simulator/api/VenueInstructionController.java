package org.omslab.simulator.api;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.omslab.common.api.VenueInstructionsApi;
import org.omslab.common.model.simulator.VenueInstruction;
import org.omslab.common.model.simulator.VenueInstruction.FaultEnum;
import org.omslab.simulator.engine.ExchangeEngine;
import org.omslab.simulator.engine.FillSlicer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * The control API ({@code oms-simulator-api.yml}, SPEC-0200): a test tells the venue how to answer an
 * order it is about to create. Off unless {@code simulator.control-api.enabled} is true; the paths do
 * not exist then.
 */
@RestController
@ConditionalOnProperty(name = "simulator.control-api.enabled", havingValue = "true")
@RequiredArgsConstructor
public class VenueInstructionController implements VenueInstructionsApi {

    private static final Set<FaultEnum> NEED_A_FILL =
            EnumSet.of(FaultEnum.LOSE_FILL, FaultEnum.FILL_BEFORE_ACCEPT, FaultEnum.BUST_FILL, FaultEnum.CORRECT_FILL);

    private final ExchangeEngine engine;

    @Override
    public ResponseEntity<Void> addInstruction(VenueInstruction instruction) {
        checkActions(instruction);
        if (!engine.instruct(instruction)) {
            throw new OrderAlreadyReceivedException();
        }
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<List<VenueInstruction>> getInstructions() {
        return ResponseEntity.ok(engine.pendingInstructions());
    }

    /** The rules between the fields, which the contract can only describe. */
    private static void checkActions(VenueInstruction instruction) {
        boolean reject = instruction.getRejectReason() != null;
        boolean fill = instruction.getFillQty() != null;
        boolean cancelRest = Boolean.TRUE.equals(instruction.getCancelRest());
        boolean delay = instruction.getDelayMs() != null && instruction.getDelayMs() > 0;

        FaultEnum fault = instruction.getFault();
        boolean onlyRepeats = fault == null || fault == FaultEnum.REPEAT_ANSWERS;
        boolean corrects = fault == FaultEnum.CORRECT_FILL;

        require(reject || fill || cancelRest || delay || fault != null, "One of rejectReason, fillQty, fault and delayMs is needed");
        require(!reject || !fill && !cancelRest, "rejectReason goes with neither fillQty nor cancelRest");
        require(!cancelRest || fill, "cancelRest needs fillQty");
        requireScale("fillQty", instruction.getFillQty());
        require(!reject || onlyRepeats, "rejectReason goes with no fault but REPEAT_ANSWERS");
        require(!cancelRest || onlyRepeats, "cancelRest goes with no fault but REPEAT_ANSWERS");
        require(!fill || fault != FaultEnum.OVERFILL, "OVERFILL goes without fillQty");
        require(!fill || !NEED_A_FILL.contains(fault) || instruction.getFillQty().signum() > 0, fault + " needs a fillQty above 0, or none");
        require(corrects == (instruction.getCorrectedQty() != null), "CORRECT_FILL needs correctedQty, and nothing else takes it");
        requireScale("correctedQty", instruction.getCorrectedQty());
    }

    private static void requireScale(String field, BigDecimal quantity) {
        require(quantity == null || quantity.stripTrailingZeros().scale() <= FillSlicer.QUANTITY_SCALE,
                field + " has more than " + FillSlicer.QUANTITY_SCALE + " decimals");
    }

    private static void require(boolean rule, String otherwise) {
        if (!rule) {
            throw new IllegalArgumentException(otherwise);
        }
    }
}

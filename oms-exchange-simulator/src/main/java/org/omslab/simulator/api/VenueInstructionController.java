package org.omslab.simulator.api;

import java.util.List;

import org.omslab.common.api.VenueInstructionsApi;
import org.omslab.common.model.simulator.VenueInstruction;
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

        require(reject || fill || cancelRest || delay, "One of rejectReason, fillQty and delayMs is needed");
        require(!reject || !fill && !cancelRest, "rejectReason goes with neither fillQty nor cancelRest");
        require(!cancelRest || fill, "cancelRest needs fillQty");
        require(!fill || instruction.getFillQty().stripTrailingZeros().scale() <= FillSlicer.QUANTITY_SCALE,
                "fillQty has more than " + FillSlicer.QUANTITY_SCALE + " decimals");
    }

    private static void require(boolean rule, String otherwise) {
        if (!rule) {
            throw new IllegalArgumentException(otherwise);
        }
    }
}

package org.omslab.core.service;

import java.util.List;

import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.repository.CommandLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

/** Reads the command log for the query API (SPEC-0046). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CommandLogReadService {

    private final CommandLogRepository commandLogRepository;

    /** Every command logged for the order, oldest first: by when it was received, then as logged. */
    public List<CommandLogEntry> findByOrderId(String orderId) {
        return commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId);
    }
}

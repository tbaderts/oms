package org.example.oms.service;

import lombok.Getter;

/**
 * A pipeline task failed on something that is not a business rule (SPEC-0134): a database error, a
 * broken invariant, a programming error. The cause is the exception the task failed with.
 *
 * <p>It is a fault, not a refusal: the command was rolled back and may succeed when sent again. REST
 * answers it with 500, whatever its cause would be answered with on its own; the Kafka listener
 * lets it through to the error policy, which reads the cause chain and retries or dead-letters the
 * record. Raised by {@link PipelineResults#rollBackAndRethrowFault}.
 */
@Getter
public class PipelineFaultException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String pipelineName;
    private final String taskName;

    public PipelineFaultException(String pipelineName, String taskName, Exception cause) {
        super(taskName + " of " + pipelineName + " failed: " + cause.getMessage(), cause);
        this.pipelineName = pipelineName;
        this.taskName = taskName;
    }
}

// RedriveAction.tsx - the Redrive button of an outbox message or a dead letter (SPEC-0099): an inline
// confirmation, one call, and the problem detail's title on an error. Shared by OutboxView and DeadLetterView.
import React, { useState } from 'react';

/** The problem detail's title of a rejected call, else the error's message. */
export function problemTitle(error: any): string {
  return error?.response?.data?.title ?? (error instanceof Error ? error.message : String(error));
}

type Step = { kind: 'idle' } | { kind: 'confirming' } | { kind: 'running' } | { kind: 'failed'; title: string };

/**
 * Redrive → "{prompt}" with Confirm and Cancel → one call of {@code redrive}, the buttons disabled
 * while it runs. Success is the caller's to show ({@code redrive} resolves); a rejection shows its
 * problem title here, and nothing else changes.
 */
const RedriveAction: React.FC<{ prompt: string; redrive: () => Promise<void> }> = ({ prompt, redrive }) => {
  const [step, setStep] = useState<Step>({ kind: 'idle' });

  const confirm = async () => {
    setStep({ kind: 'running' });
    try {
      await redrive();
      setStep({ kind: 'idle' });
    } catch (error) {
      setStep({ kind: 'failed', title: problemTitle(error) });
    }
  };

  return (
    <div className="ops-redrive">
      {step.kind === 'confirming' || step.kind === 'running' ? (
        <div className="ops-redrive-confirm">
          <span>{prompt}</span>
          <button type="button" className="ops-button" onClick={confirm} disabled={step.kind === 'running'}>
            Confirm
          </button>
          <button type="button" className="ops-button" onClick={() => setStep({ kind: 'idle' })} disabled={step.kind === 'running'}>
            Cancel
          </button>
        </div>
      ) : (
        <button type="button" className="ops-button" onClick={() => setStep({ kind: 'confirming' })}>
          Redrive
        </button>
      )}
      {step.kind === 'failed' && <p className="ops-error-text" role="alert">Redrive refused: {step.title}</p>}
    </div>
  );
};

export default RedriveAction;

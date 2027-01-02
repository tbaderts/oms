import type { RunSummary } from '../../shared/types';

const TONES: Record<RunSummary['status'], string> = {
  PREFLIGHT: 'bg-info-bg text-info',
  RUNNING: 'bg-info-bg text-info',
  DRAINING: 'bg-info-bg text-info',
  COMPLETED: 'bg-success-bg text-success',
  STOPPED: 'bg-warning-bg text-warning',
  REFUSED: 'bg-danger-bg text-danger',
  FAILED: 'bg-danger-bg text-danger',
};

/** The status of a run, in the tone that oms-ui gives such a value. */
export function StatusBadge({ status }: { status: RunSummary['status'] }) {
  return <span className={`rounded-sm px-2 py-0.5 text-xs font-semibold ${TONES[status]}`}>{status}</span>;
}

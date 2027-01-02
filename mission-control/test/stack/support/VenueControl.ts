/** What goes wrong with the venue's answer (SPEC-0202); each is described in oms-simulator-api.yml. */
export type Fault = 'REPEAT_ANSWERS' | 'LOSE_ACCEPT' | 'LOSE_FILL' | 'FILL_BEFORE_ACCEPT' | 'OVERFILL' | 'BUST_FILL' | 'CORRECT_FILL';

/** What the venue does with one order (oms-contracts, oms-simulator-api.yml). */
export interface Instruction {
  /** Reject the order with this text. */
  rejectReason?: string;
  /** Fill only this much, in one execution, and leave the rest open. */
  fillQty?: number;
  /** After the fill, cancel the rest. */
  cancelRest?: boolean;
  /** Answer the new order only after this time. */
  delayMs?: number;
  fault?: Fault;
  /** What CORRECT_FILL corrects the fill to. */
  correctedQty?: number;
}

/** The order is named by what its client chose, because the venue answers before its orderId is known. */
export type OrderInstruction = Instruction & { sessionId: string; clOrdId: string };

export const instructionsUrl = (simulatorUrl: string) => `${simulatorUrl}/api/simulator/instructions`;

/** Tells the simulated venue how to answer an order that is still to be created. */
export async function instructVenue(simulatorUrl: string, instruction: OrderInstruction): Promise<void> {
  const res = await fetch(instructionsUrl(simulatorUrl), {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(instruction),
    signal: AbortSignal.timeout(15_000),
  });
  const answer = await res.text();
  if (res.status !== 204) throw new Error(`the exchange simulator took no instruction for ${instruction.clOrdId}: expected HTTP 204, seen ${res.status} ${answer}`);
}

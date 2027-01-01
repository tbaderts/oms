/** Every decimal of the order and execution messages has this scale (oms-contracts, `scale: 8`). */
const SCALE = 1e8;

/** An Avro decimal, big-endian two's complement, as a number; null when the field is null. Exact up to 2^53 / 10^8. */
export function decimal(value: unknown): number | null {
  if (!Buffer.isBuffer(value)) return null;
  if (value.length === 0) return 0;
  return Number(BigInt.asIntN(value.length * 8, BigInt(`0x${value.toString('hex')}`))) / SCALE;
}

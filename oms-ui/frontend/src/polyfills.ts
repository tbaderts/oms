// The rsocket libraries expect a global Buffer, as webpack's ProvidePlugin gave them under CRA.
// Imported first in index.tsx so it runs before any rsocket module (SPEC-0110).
import { Buffer } from 'buffer';

(globalThis as unknown as { Buffer?: typeof Buffer }).Buffer ??= Buffer;

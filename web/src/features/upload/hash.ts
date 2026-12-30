/** Asks the hashing worker (hash.worker.ts) for a piece's SHA-256, in hex; the worker starts at the first piece. */
let worker: Worker | null = null;
let asked = 0;
const waiting = new Map<number, { resolve: (hex: string) => void; reject: (why: Error) => void }>();

const unreadable = () => new Error("This file couldn't be read. Choose it again.");

function start(): Worker {
  const started = new Worker(new URL("./hash.worker.ts", import.meta.url), { type: "module" });
  started.onmessage = (event: MessageEvent<{ id: number; hex: string | null }>) => {
    const { id, hex } = event.data;
    const piece = waiting.get(id);
    waiting.delete(id);
    if (hex === null) {
      piece?.reject(unreadable());
    } else {
      piece?.resolve(hex);
    }
  };
  // It didn't load, or stopped: whatever was asked of it fails, and the next piece starts another.
  started.onerror = () => {
    worker = null;
    started.terminate();
    waiting.forEach((piece) => piece.reject(unreadable()));
    waiting.clear();
  };
  return started;
}

export function hashPiece(piece: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const id = ++asked;
    waiting.set(id, { resolve, reject });
    (worker ??= start()).postMessage({ id, piece });
  });
}

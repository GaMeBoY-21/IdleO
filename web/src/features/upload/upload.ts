import { ApiError } from "@/api/errors";
import type { components } from "@/api/schema.gen";
import { fingerprint, totalBytes, type Chosen } from "./chosen-files";
import { hashPiece } from "./hash";
import { Cancelled, PartFailed, putPart, type PartRequest } from "./part-put";
import { browserResumeStore, type ResumeStore, type Unfinished } from "./upload-resume";

type UploadDetail = components["schemas"]["UploadDetail"];
type PartLink = components["schemas"]["UploadPartLink"];
type UploadedPart = components["schemas"]["UploadedPart"];
type PieceAsked = components["schemas"]["PieceLinkRequest"];
type PieceLink = components["schemas"]["UploadPieceLink"];
type SentPiece = components["schemas"]["SentPiece"];

/**
 * A folder of files, or one file, uploaded straight to storage (ADR 0019, ADR 0022), as home internet allows:
 * - `POST /v1/uploads` opens it with each file's path and size, asking to send it in pieces (ADR 0104);
 * - links are signed on demand (`POST /v1/uploads/{id}/piece-urls`), a hundred at a time, so 2,560 pieces never ask
 *   for 2,560 links at once; each piece is a slice of its file (Blob.slice), never a whole file in memory, PUT three at
 *   a time, and hashed in a worker (hash.ts);
 * - each piece is then recorded with its length and SHA-256 (`POST /v1/uploads/{id}/pieces`), a few seconds' worth to
 *   a call, and the upload is ready once every piece is;
 * - the upload's id and its Idempotency-Key are remembered in IndexedDB (upload-resume.ts): choosing the same files
 *   again, after a reload or a dropped connection, opens the same upload and sends only what the server says storage
 *   doesn't have;
 * - an upload opened in parts (an appeal's file, or one begun before pieces) is sent in parts as it always was, each
 *   ETag remembered, and every file completed at the end (`POST /v1/uploads/{id}/complete`);
 * - a failed send is retried three times with backoff; an expired link (403) gets a fresh one;
 * - progress counts bytes storage has taken, not bytes handed to the browser, with speed and time left;
 * - cancelling aborts every request, deletes the upload and forgets it.
 */
export interface UploadApi {
  create: (
    name: string,
    files: { path: string; sizeBytes: number }[],
    idempotencyKey: string,
  ) => Promise<UploadDetail>;
  partLinks: (id: string, path: string, partNumbers: number[]) => Promise<PartLink[]>;
  complete: (id: string, files: { path: string; parts: UploadedPart[] }[]) => Promise<unknown>;
  pieceLinks: (id: string, pieces: PieceAsked[]) => Promise<PieceLink[]>;
  record: (id: string, pieces: SentPiece[]) => Promise<unknown>;
  remove: (id: string) => Promise<unknown>;
}

export type UploadPhase = "starting" | "uploading" | "completing" | "ready" | "failed" | "cancelled";

export interface UploadProgress {
  phase: UploadPhase;
  uploadId: string | null;
  /** Sent in pieces, so it can be rented while it's still going up (ADR 0104). */
  inPieces: boolean;
  sentBytes: number;
  totalBytes: number;
  /** Whole percent of bytes storage has taken; 100 only once the upload is ready. */
  percent: number;
  bytesPerSecond: number | null;
  secondsLeft: number | null;
  /** Parts storage already had from an earlier try, so weren't sent again; 0 for a fresh upload. */
  resumedParts: number;
  error: unknown;
}

export interface UploadDeps {
  api: UploadApi;
  resume?: ResumeStore;
  request?: () => PartRequest;
  now?: () => number;
  sleep?: (ms: number) => Promise<void>;
  idempotencyKey?: () => string;
  /** A piece's SHA-256, in hex. */
  hash?: (piece: Blob) => Promise<string>;
}

const CONCURRENCY = 3;
/** The most links, recorded pieces, or files to complete, one request takes, as the API allows. */
const PER_REQUEST = 100;
const RETRIES = 3;
/** Speed is measured over the last few seconds, so it follows the connection without jumping about. */
const SPEED_WINDOW_MS = 5_000;
/** How long sent pieces wait to be recorded together, so a long upload stays well inside the API's request limit. */
const RECORD_EVERY_MS = 5_000;

const partKey = (path: string, number: number) => `${number}:${path}`;

export class Upload {
  private readonly chosen: Chosen;
  private readonly fp: string;
  private readonly total: number;
  private readonly deps: Required<UploadDeps>;
  private readonly inFlight = new Set<PartRequest>();
  /** Bytes storage has taken of each part sent in this try; a part being retried starts again from 0. */
  private readonly sent = new Map<string, number>();
  /** Bytes storage already had when this try started: whole files, and parts from an earlier try. */
  private base = 0;
  private readonly links = new Map<string, Map<number, string>>();
  private readonly fetching = new Map<string, Promise<void>>();
  private readonly samples: { at: number; bytes: number }[] = [];
  private unfinished: Unfinished | null = null;
  /** Links asked for pieces, the request for more under way, and the pieces sent but not yet recorded. */
  private readonly pieceUrls = new Map<string, string>();
  private askingPieces: Promise<void> | null = null;
  private waiting: SentPiece[] = [];
  private recordedAt = 0;
  private recording: Promise<void> = Promise.resolve();
  /** Sends what's waiting when its time comes, though no later piece finishes and sends it. */
  private recordTimer: ReturnType<typeof setTimeout> | undefined;
  private readonly listeners = new Set<(progress: UploadProgress) => void>();
  private cancelled = false;
  /** A part failed for good: the other parts stop too. */
  private failed = false;
  private progress: UploadProgress;

  constructor(chosen: Chosen, deps: UploadDeps, onProgress: (progress: UploadProgress) => void) {
    this.chosen = chosen;
    this.fp = fingerprint(chosen);
    this.total = totalBytes(chosen);
    this.listeners.add(onProgress);
    this.deps = {
      resume: browserResumeStore,
      request: () => new XMLHttpRequest() as unknown as PartRequest,
      now: () => performance.now(),
      sleep: (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
      idempotencyKey: () => crypto.randomUUID(),
      hash: hashPiece,
      ...deps,
    };
    this.progress = {
      phase: "starting",
      uploadId: null,
      inPieces: false,
      sentBytes: 0,
      totalBytes: this.total,
      percent: 0,
      bytesPerSecond: null,
      secondsLeft: null,
      resumedParts: 0,
      error: null,
    };
  }

  /** The upload they're going to, once opened. */
  get uploadId(): string | null {
    return this.progress.uploadId;
  }

  /** Hears the progress from now on, starting with how it stands. */
  watch(listener: (progress: UploadProgress) => void): void {
    this.listeners.add(listener);
    listener(this.progress);
  }

  /**
   * Uploads the files, or carries on with them; resolves with the upload's id once it's ready. After it failed, starting
   * it again carries on in the same upload.
   */
  async start(): Promise<string> {
    if (this.failed) {
      this.again();
    }
    try {
      const opened = await this.open();
      const id = opened.upload.id;
      this.update({ uploadId: id });
      const pieceSize = opened.upload.pieceSizeBytes;
      this.update({ inPieces: pieceSize != null });
      if (opened.upload.status === "ready") {
        this.base = this.total;
      } else if (pieceSize != null) {
        await this.inPieces(opened, pieceSize);
      } else {
        await this.inParts(opened);
      }
      this.throwIfCancelled();
      await this.deps.resume.forget(this.fp);
      this.update({ phase: "ready", sentBytes: this.total, percent: 100, secondsLeft: 0 });
      return id;
    } catch (error) {
      if (this.cancelled) {
        throw new Cancelled("cancelled");
      }
      this.update({ phase: "failed", error });
      this.failed = true;
      this.abortAll();
      throw error;
    }
  }

  /** As it was before its first request, keeping which upload it was. */
  private again(): void {
    this.failed = false;
    this.base = 0;
    [this.sent, this.links, this.fetching, this.pieceUrls].forEach((each) => each.clear());
    this.samples.length = 0;
    this.askingPieces = null;
    this.waiting = [];
    this.recording = Promise.resolve();
    this.update({ phase: "starting", bytesPerSecond: null, secondsLeft: null, error: null });
  }

  /** Every piece storage doesn't have yet, sent and recorded. */
  private async inPieces(opened: UploadDetail, pieceSize: number): Promise<void> {
    const id = opened.upload.id;
    const files = new Map(this.chosen.files.map(({ path, file }) => [path, file]));
    const todo: PieceAsked[] = [];
    let resumed = 0;
    for (const file of opened.files) {
      const arrived = new Set(file.arrivedPieces);
      for (let number = 1; number <= file.pieceCount; number++) {
        const storedBytes = Math.min(pieceSize, file.sizeBytes - (number - 1) * pieceSize);
        if (arrived.has(number)) {
          this.base += storedBytes;
          resumed++;
        } else {
          todo.push({ path: file.path, number, storedBytes });
        }
      }
    }
    this.throwIfCancelled();
    this.measure();
    this.update({ phase: "uploading", resumedParts: resumed });
    this.recordedAt = this.deps.now();
    const worker = async () => {
      for (let piece = todo.shift(); piece !== undefined; piece = todo.shift()) {
        await this.piece(id, pieceSize, files.get(piece.path)!, piece, todo);
      }
    };
    await Promise.all(Array.from({ length: Math.min(CONCURRENCY, todo.length) }, worker));
    this.throwIfCancelled();
    await this.record(id);
  }

  private async piece(
    id: string,
    pieceSize: number,
    file: File,
    piece: PieceAsked,
    todo: readonly PieceAsked[],
  ): Promise<void> {
    const start = (piece.number - 1) * pieceSize;
    const body = file.slice(start, start + piece.storedBytes);
    const key = partKey(piece.path, piece.number);
    const [sha256] = await Promise.all([
      this.deps.hash(body),
      this.send(
        key,
        body,
        () => this.pieceLink(id, piece, todo),
        () => this.pieceUrls.delete(key),
      ),
    ]);
    const { path, number, storedBytes } = piece;
    this.waiting.push({ path, number, originalBytes: storedBytes, storedBytes, sha256, encoding: "plain" });
    const due = this.recordedAt + RECORD_EVERY_MS - this.deps.now();
    if (this.waiting.length >= PER_REQUEST || due <= 0) {
      await this.record(id);
    } else {
      // A failure stays in `recording`, where the next piece, or the end, meets it.
      this.recordTimer ??= setTimeout(() => void this.record(id).catch(() => undefined), due);
    }
  }

  /** Records what has been sent, one call after another. */
  private record(id: string): Promise<void> {
    this.stopRecordTimer();
    this.recordedAt = this.deps.now();
    this.recording = this.recording.then(async () => {
      while (this.waiting.length > 0) {
        const batch = this.waiting.slice(0, PER_REQUEST);
        await this.patiently(() => this.deps.api.record(id, batch));
        this.waiting.splice(0, batch.length);
      }
    });
    return this.recording;
  }

  /** The link for one piece, asking for it and the next still to send, a hundred at most. */
  private async pieceLink(id: string, piece: PieceAsked, todo: readonly PieceAsked[]): Promise<string> {
    const key = partKey(piece.path, piece.number);
    for (;;) {
      const url = this.pieceUrls.get(key);
      if (url) {
        return url;
      }
      if (this.askingPieces) {
        await this.askingPieces;
        continue;
      }
      const next = todo.filter((each) => !this.pieceUrls.has(partKey(each.path, each.number)));
      const wanted = [piece, ...next].slice(0, PER_REQUEST);
      this.askingPieces = this.patiently(() => this.deps.api.pieceLinks(id, wanted)).then((links) => {
        links.forEach((link) => this.pieceUrls.set(partKey(link.path, link.number), link.url));
      });
      try {
        await this.askingPieces;
      } finally {
        this.askingPieces = null;
      }
      this.throwIfCancelled();
      if (!this.pieceUrls.has(key)) {
        throw new Error(`no link for piece ${piece.number} of ${piece.path}`);
      }
    }
  }

  /** What `call` answers, waiting out the API's request limit a few times. */
  private async patiently<T>(call: () => Promise<T>): Promise<T> {
    for (let tries = 1; ; tries++) {
      try {
        return await call();
      } catch (error) {
        if (!(error instanceof ApiError && error.status === 429) || tries > RETRIES) {
          throw error;
        }
        await this.deps.sleep(10_000 * tries);
        this.throwIfCancelled();
      }
    }
  }

  /** Every part the record doesn't have, sent, and every unfinished file completed. */
  private async inParts(opened: UploadDetail): Promise<void> {
    const id = opened.upload.id;
    const partSize = opened.upload.partSizeBytes;
    const record = this.unfinished!;
    const files = new Map(this.chosen.files.map(({ path, file }) => [path, file]));
    const todo: { path: string; number: number }[] = [];
    const left = opened.files.filter((file) => !file.done);
    let resumed = 0;
    for (const file of opened.files) {
      if (file.done) {
        this.base += file.sizeBytes;
        continue;
      }
      const taken = (record.parts[file.path] ??= {});
      for (let number = 1; number <= file.partCount; number++) {
        if (taken[number]) {
          this.base += Math.min(partSize, file.sizeBytes - (number - 1) * partSize);
          resumed++;
        } else {
          todo.push({ path: file.path, number });
        }
      }
    }
    this.throwIfCancelled();
    // Where speed is measured from: what storage has, now.
    this.measure();
    this.update({ phase: "uploading", resumedParts: resumed });
    const worker = async () => {
      for (let next = todo.shift(); next !== undefined; next = todo.shift()) {
        const { path, number } = next;
        const etag = await this.part(id, partSize, files.get(path)!, path, number, todo);
        record.parts[path]![number] = etag;
        void this.deps.resume.write(this.fp, record);
      }
    };
    await Promise.all(Array.from({ length: Math.min(CONCURRENCY, todo.length) }, worker));
    this.throwIfCancelled();
    this.update({ phase: "completing" });
    const finished = left.map((file) => ({
      path: file.path,
      parts: Object.entries(record.parts[file.path] ?? {})
        .map(([number, etag]) => ({ number: Number(number), etag }))
        .sort((a, b) => a.number - b.number),
    }));
    for (let from = 0; from < finished.length; from += PER_REQUEST) {
      await this.deps.api.complete(id, finished.slice(from, from + PER_REQUEST));
      this.throwIfCancelled();
    }
  }

  /** Stops every request, deletes what was uploaded, and forgets it. */
  async cancel(): Promise<void> {
    if (this.cancelled || this.progress.phase === "ready") {
      return;
    }
    this.cancelled = true;
    this.abortAll();
    this.update({ phase: "cancelled" });
    await this.deps.resume.forget(this.fp);
    if (this.progress.uploadId !== null) {
      await this.deps.api.remove(this.progress.uploadId);
    }
  }

  /**
   * The upload these files went to before, if this browser remembers one that's still pending or ready, opened again
   * with its key; otherwise a new one.
   */
  private async open(): Promise<UploadDetail> {
    const { api, resume } = this.deps;
    const specs = this.chosen.files.map(({ path, file }) => ({ path, sizeBytes: file.size }));
    const saved = this.unfinished ?? (await resume.read(this.fp));
    if (saved) {
      try {
        const again = await api.create(this.chosen.name, specs, saved.key);
        if (
          again.upload.id === saved.uploadId &&
          (again.upload.status === "pending" || again.upload.status === "ready")
        ) {
          this.unfinished = saved;
          return again;
        }
      } catch (error) {
        if (!(error instanceof ApiError && error.status < 500)) {
          throw error;
        }
      }
      // Gone, failed, or refused: start over.
      this.unfinished = null;
      await resume.forget(this.fp);
    }
    const key = this.deps.idempotencyKey();
    const opened = await api.create(this.chosen.name, specs, key);
    this.unfinished = { uploadId: opened.upload.id, key, parts: {} };
    await resume.write(this.fp, this.unfinished);
    return opened;
  }

  private part(
    id: string,
    partSize: number,
    file: File,
    path: string,
    number: number,
    todo: readonly { path: string; number: number }[],
  ): Promise<string> {
    const start = (number - 1) * partSize;
    return this.send(
      partKey(path, number),
      file.slice(start, Math.min(start + partSize, file.size)),
      () => this.link(id, path, number, todo),
      () => this.links.get(path)?.delete(number),
    );
  }

  /** PUTs one part or piece to its link, which `link` asks for and `forget` drops once it has expired. */
  private async send(
    key: string,
    body: Blob,
    link: () => Promise<string>,
    forget: () => void,
  ): Promise<string> {
    let failures = 0;
    let refreshes = 0;
    for (;;) {
      this.throwIfCancelled();
      try {
        const url = await link();
        const request = this.deps.request();
        this.inFlight.add(request);
        try {
          return await putPart(request, url, body, (bytes) => {
            this.sent.set(key, bytes);
            this.measure();
          });
        } finally {
          this.inFlight.delete(request);
        }
      } catch (error) {
        this.throwIfCancelled();
        this.sent.set(key, 0);
        this.measure();
        if (error instanceof PartFailed && error.status === 403 && refreshes < RETRIES) {
          // The link has expired: forget it, so the next try asks for a fresh one.
          refreshes++;
          forget();
          continue;
        }
        if (++failures > RETRIES) {
          throw error;
        }
        await this.deps.sleep(1_000 * 2 ** (failures - 1));
      }
    }
  }

  /** The link for one part, asking for it and the file's next parts still to send, a hundred at most. */
  private async link(
    id: string,
    path: string,
    number: number,
    todo: readonly { path: string; number: number }[],
  ): Promise<string> {
    for (;;) {
      const url = this.links.get(path)?.get(number);
      if (url) {
        return url;
      }
      const asking = this.fetching.get(path);
      if (asking) {
        await asking;
        continue;
      }
      const wanted = [number, ...todo.filter((part) => part.path === path).map((part) => part.number)].slice(
        0,
        PER_REQUEST,
      );
      const fetch = this.deps.api.partLinks(id, path, wanted).then((links) => {
        const known = this.links.get(path) ?? new Map<number, string>();
        links.forEach((link) => known.set(link.number, link.url));
        this.links.set(path, known);
      });
      this.fetching.set(path, fetch);
      try {
        await fetch;
      } finally {
        this.fetching.delete(path);
      }
      this.throwIfCancelled();
      if (!this.links.get(path)?.has(number)) {
        throw new Error(`no link for part ${number} of ${path}`);
      }
    }
  }

  /** Progress from the bytes storage has taken, with the speed over the last few seconds and the time left. */
  private measure(): void {
    const sentBytes = this.base + [...this.sent.values()].reduce((sum, bytes) => sum + bytes, 0);
    const at = this.deps.now();
    this.samples.push({ at, bytes: sentBytes });
    while (this.samples.length > 2 && at - this.samples[0]!.at > SPEED_WINDOW_MS) {
      this.samples.shift();
    }
    const first = this.samples[0]!;
    const elapsed = (at - first.at) / 1000;
    const bytesPerSecond =
      elapsed >= 0.5 && sentBytes > first.bytes ? (sentBytes - first.bytes) / elapsed : null;
    this.update({
      sentBytes,
      // Never 100 until storage has put the parts together.
      percent: Math.min(99, Math.floor((sentBytes / Math.max(1, this.total)) * 100)),
      bytesPerSecond,
      secondsLeft: bytesPerSecond === null ? null : Math.ceil((this.total - sentBytes) / bytesPerSecond),
    });
  }

  private update(change: Partial<UploadProgress>): void {
    if ((this.cancelled && change.phase !== "cancelled") || this.failed) {
      return;
    }
    this.progress = { ...this.progress, ...change };
    this.listeners.forEach((listener) => listener(this.progress));
  }

  private throwIfCancelled(): void {
    if (this.cancelled || this.failed) {
      throw new Cancelled("cancelled");
    }
  }

  private stopRecordTimer(): void {
    clearTimeout(this.recordTimer);
    this.recordTimer = undefined;
  }

  private abortAll(): void {
    this.stopRecordTimer();
    for (const request of this.inFlight) {
      request.abort();
    }
    this.inFlight.clear();
  }
}

export const isCancelled = (error: unknown) => error instanceof Cancelled;

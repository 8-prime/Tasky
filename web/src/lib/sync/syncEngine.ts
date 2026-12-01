import { RejectCode, type RejectedOp, type SyncRequest, type SyncResponse } from '../api/tasky-api';
import type { Hlc } from './hlc';
import type { LocalStore } from './localStore';

export type SyncApi = (householdId: string, request: SyncRequest) => Promise<SyncResponse>;

/** Who we sync as. */
export interface SyncTarget {
  api: SyncApi;
  householdId: string;
}

const MAX_ROUNDS = 20;

/**
 * Sends the outbox and pulls changes with `POST /households/{hid}/sync` until caught up.
 * Only one sync runs at a time; calls made while one runs wait for it and then run again.
 */
export class SyncEngine {
  private running: Promise<boolean> | undefined;
  private again = false;
  /** Latest cursor announced by the live socket; a sync is due while it's ahead of ours. */
  knownServerCursor = 0;

  constructor(
    private readonly store: LocalStore,
    private readonly hlc: Hlc,
    private readonly target: () => SyncTarget | undefined,
    /** Rejected ops worth telling the user about (`validation`, `invalid_reference`). */
    private readonly onRejected: (r: RejectedOp) => void = () => {},
    private readonly batchSize = 1000,
    private readonly pageSize = 500,
  ) {}

  /**
   * Runs a full sync. Rejects with the request's error when the server can't be reached or
   * refuses. Resolves false if not signed in.
   */
  sync(): Promise<boolean> {
    if (this.running) {
      // Something changed since the running sync started: go again once it's done.
      this.again = true;
      return this.running;
    }
    this.running = (async () => {
      try {
        let result: boolean;
        do {
          this.again = false;
          result = await this.runOnce();
        } while (this.again && result);
        return result;
      } finally {
        this.running = undefined;
      }
    })();
    return this.running;
  }

  get busy(): boolean {
    return this.running !== undefined;
  }

  private async runOnce(): Promise<boolean> {
    const t = this.target();
    if (!t) return false;
    // Leftovers from an interrupted sync are simply sent again; ops are idempotent.
    this.store.releaseInFlight();
    let rounds = 0;
    for (;;) {
      const batch = this.store.takeBatch(this.batchSize);
      const request: SyncRequest = {
        since: this.store.cursor,
        ops: batch.map((r) => r.op),
        limit: this.pageSize,
      };
      let response: SyncResponse;
      try {
        response = await t.api(t.householdId, request);
      } catch (e) {
        this.store.releaseInFlight();
        throw e;
      }
      this.hlc.observeServerTime(response.server_time_ms);
      // Signed out (or switched accounts) while the request was running: drop the answer.
      if (this.target()?.householdId !== t.householdId) return false;
      const applied = this.store.applySyncResponse(batch, response);
      for (const [, r] of applied.rejected) {
        console.warn(`op rejected: ${r.code} ${r.entity_id}: ${r.message}`);
        if (r.code === RejectCode.Validation || r.code === RejectCode.InvalidReference) this.onRejected(r);
      }
      rounds++;
      if (response.has_more) continue;
      // Edits made while this request was in flight go out right away, within reason.
      if (this.store.hasUnsent() && rounds < MAX_ROUNDS) continue;
      return true;
    }
  }
}

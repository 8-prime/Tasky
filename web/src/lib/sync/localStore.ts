import type { EntityData, Entity, ItemAlias, Op, OpAction, RejectedOp, SyncResponse } from '../api/tasky-api';
import { applyOp, inverseOp, materialize, remapItem } from './opApplier';

/** One step of undoing an edit: an action for an entity. */
export type UndoStep = [entityId: string, action: OpAction];

export interface OutboxRow {
  seq: number;
  entityId: string;
  op: Op;
  inFlight: boolean;
}

export interface Applied {
  rejected: Array<[OutboxRow, RejectedOp]>;
}

/**
 * The household's data, in memory (the web client is online-only: a reload starts with a full
 * sync, so nothing is persisted).
 *
 * Invariant, as in the Android app's LocalStore: for every entity, the visible state (what the
 * UI reads) equals the last server state with all pending outbox ops for that entity applied on
 * top ([materialize]). Local edits apply their op to the visible state and append it to the
 * outbox; sync results update the server state and recompute the affected visible entities.
 */
export class LocalStore {
  private readonly server = new Map<string, EntityData>();
  private readonly visible = new Map<string, EntityData>();
  private outbox: OutboxRow[] = [];
  private nextSeq = 1;
  private _cursor = 0;
  private readonly listeners = new Set<() => void>();
  /** Incremented on every change, so views can cache derived data. */
  revision = 0;

  constructor(private readonly me: () => string | undefined) {}

  /** Called after every change (local edit or sync result). */
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private changed(): void {
    this.revision++;
    for (const l of this.listeners) l();
  }

  get(id: string): EntityData | undefined {
    return this.visible.get(id);
  }

  /** Visible entities, in no particular order. */
  entries(): IterableIterator<[string, EntityData]> {
    return this.visible.entries();
  }

  serverState(id: string): EntityData | undefined {
    return this.server.get(id);
  }

  get cursor(): number {
    return this._cursor;
  }

  /**
   * Applies ops optimistically and queues them for the server. Returns what undoes them:
   * [entity id, action] pairs in the order to apply them (the reverse of [ops]).
   */
  commit(ops: Op[]): UndoStep[] {
    if (ops.length === 0) return [];
    const user = this.me();
    const undo: UndoStep[] = [];
    for (const op of ops) {
      this.outbox.push({ seq: this.nextSeq++, entityId: op.entity_id, op, inFlight: false });
      const current = this.visible.get(op.entity_id);
      const inverse = inverseOp(current, op.action);
      if (inverse) undo.push([op.entity_id, inverse]);
      this.put(op.entity_id, applyOp(current, op.action, user));
    }
    this.changed();
    return undo.reverse();
  }

  /** Takes up to [limit] unsent ops and marks them in flight. */
  takeBatch(limit: number): OutboxRow[] {
    const rows = this.outbox.filter((r) => !r.inFlight).slice(0, limit);
    for (const r of rows) r.inFlight = true;
    return rows;
  }

  /** After a failed request: everything goes back to unsent (ops are idempotent). */
  releaseInFlight(): void {
    for (const r of this.outbox) r.inFlight = false;
  }

  hasUnsent(): boolean {
    return this.outbox.some((r) => !r.inFlight);
  }

  get pendingCount(): number {
    return this.outbox.length;
  }

  /**
   * Applies one sync response.
   *
   * [batch] are the ops sent with this request. They stay in the outbox (in flight, still
   * overlaying the visible state) until the last page (`has_more = false`) arrives, so
   * optimistic values don't flicker back while later pages bring their effects.
   */
  applySyncResponse(batch: OutboxRow[], response: SyncResponse): Applied {
    const touched = new Set<string>();

    // 1. Rejected ops are dropped at once; the server state will correct the visible state.
    const rejected: Array<[OutboxRow, RejectedOp]> = [];
    for (const r of response.rejected) {
      const row = batch[r.index];
      if (row) rejected.push([row, r]);
    }
    if (rejected.length > 0) {
      const drop = new Set(rejected.map(([row]) => row.seq));
      this.outbox = this.outbox.filter((r) => !drop.has(r.seq));
      for (const [row] of rejected) touched.add(row.entityId);
    }

    // 2. Full resync: drop all synced data but keep the outbox.
    if (response.full_resync) {
      this.server.clear();
      this.visible.clear();
      for (const r of this.outbox) touched.add(r.entityId);
    }

    // 3. Aliases: queued ops must stop mentioning the merged item.
    for (const alias of response.aliases) this.remapOutbox(alias);

    // 4. Server state.
    for (const change of response.changes) {
      this.storeServerState(change);
      touched.add(change.id);
    }

    // 5. Last page: the batches sent during this sync are now reflected in server state.
    if (!response.has_more) {
      for (const r of this.outbox) if (r.inFlight) touched.add(r.entityId);
      this.outbox = this.outbox.filter((r) => !r.inFlight);
    }

    // 6. Recompute visible state.
    for (const a of response.aliases) touched.add(a.alias_id);
    this.recompute(touched);
    for (const a of response.aliases) this.remapVisibleItems(a.alias_id, a.target_id);

    this._cursor = response.cursor;
    this.changed();
    return { rejected };
  }

  private storeServerState(change: Entity): void {
    if (change.deleted) this.server.delete(change.id);
    else this.server.set(change.id, change.data);
  }

  private remapOutbox(alias: ItemAlias): void {
    for (const row of this.outbox) {
      const mapped = remapItem(row.op, alias.alias_id, alias.target_id);
      if (mapped !== row.op) {
        row.op = mapped;
        row.entityId = mapped.entity_id;
      }
    }
  }

  /** Points contributions and ingredients that use a merged item at the item it was merged into. */
  private remapVisibleItems(alias: string, target: string): void {
    for (const [id, data] of this.visible) {
      if ((data.type === 'contribution' || data.type === 'meal_ingredient') && data.value.item_id === alias) {
        this.visible.set(id, { type: data.type, value: { ...data.value, item_id: target } } as EntityData);
      }
    }
  }

  /** visible(id) = server(id) + pending ops(id). */
  recompute(ids: Iterable<string>): void {
    const user = this.me();
    for (const id of ids) {
      const ops = this.outbox.filter((r) => r.entityId === id).map((r) => r.op);
      this.put(id, materialize(this.server.get(id), ops, user));
    }
  }

  private put(id: string, data: EntityData | undefined): void {
    if (data) this.visible.set(id, data);
    else this.visible.delete(id);
  }

  /** Forgets everything, including the outbox (sign-out). */
  wipe(): void {
    this.server.clear();
    this.visible.clear();
    this.outbox = [];
    this._cursor = 0;
    this.changed();
  }
}

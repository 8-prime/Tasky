import { beforeEach, describe, expect, it } from 'vitest';
import {
  RejectCode,
  type Entity,
  type EntityData,
  type ItemAlias,
  type Op,
  type OpAction,
  type RejectedOp,
  type SyncRequest,
  type SyncResponse,
} from '../api/tasky-api';
import { Hlc } from './hlc';
import { LocalStore } from './localStore';
import { SyncEngine } from './syncEngine';

/** Outbox replay and sync-loop behaviour against a scripted server (mirrors the Android SyncEngineTest). */
describe('SyncEngine', () => {
  let now: number;
  let hlc: Hlc;
  let store: LocalStore;
  let requests: SyncRequest[];
  let handler: (req: SyncRequest) => Promise<SyncResponse> | SyncResponse;
  let rejections: RejectedOp[];
  let engine: SyncEngine;

  beforeEach(() => {
    now = 1_800_000_000_000;
    hlc = new Hlc('test', undefined, () => now);
    store = new LocalStore(() => 'me');
    requests = [];
    rejections = [];
    handler = () => response();
    engine = new SyncEngine(
      store,
      hlc,
      () => ({
        householdId: 'H',
        api: async (_hid, req) => {
          requests.push(req);
          return handler(req);
        },
      }),
      (r) => rejections.push(r),
    );
  });

  function response(
    o: { changes?: Entity[]; cursor?: number; rejected?: RejectedOp[]; aliases?: ItemAlias[]; hasMore?: boolean; fullResync?: boolean } = {},
  ): SyncResponse {
    return {
      changes: o.changes ?? [],
      aliases: o.aliases ?? [],
      rejected: o.rejected ?? [],
      cursor: o.cursor ?? 1,
      has_more: o.hasMore ?? false,
      full_resync: o.fullResync ?? false,
      server_time_ms: now + 1234,
    };
  }
  const entity = (id: string, seq: number, data: EntityData, deleted = false): Entity => ({ id, seq, deleted, data, updated_by: 'u', updated_at_ms: now });
  const op = (id: string, action: OpAction): Op => ({ entity_id: id, hlc: hlc.next(), action });
  const item = (name: string, category?: string): EntityData => ({ type: 'item', value: { name, category_id: category } });
  const contribution = (itemId: string): EntityData => ({
    type: 'contribution',
    value: { list_id: 'L', item_id: itemId, amount: 1, unit: 'l', purchased: false, archived: false },
  });

  it('commits optimistically and a sync drops the batch', async () => {
    store.commit([op('i1', { type: 'create', value: item('Milk') })]);
    expect(store.get('i1')).toEqual(item('Milk'));
    expect(store.pendingCount).toBe(1);
    handler = (req) => {
      expect(req.since).toBe(0);
      expect(req.ops).toHaveLength(1);
      return response({ changes: [entity('i1', 1, item('Milk', 'Dairy'))], cursor: 1 });
    };
    expect(await engine.sync()).toBe(true);
    expect(store.pendingCount).toBe(0);
    expect(store.get('i1')).toEqual(item('Milk', 'Dairy'));
    expect(store.cursor).toBe(1);
    expect(hlc.offsetMs).toBe(1234);
  });

  it('keeps edits made during a request and sends them next', async () => {
    store.commit([op('i1', { type: 'create', value: item('Milk') })]);
    let round = 0;
    handler = (req) => {
      round++;
      if (round === 1) {
        // The user edits while the request is in flight.
        store.commit([op('i1', { type: 'set_item', value: { type: 'category_id', value: 'Dairy' } })]);
        return response({ changes: [entity('i1', 1, item('Milk'))], cursor: 1 });
      }
      expect(req.since).toBe(1);
      expect(req.ops!.map((o) => o.action)).toEqual([{ type: 'set_item', value: { type: 'category_id', value: 'Dairy' } }]);
      return response({ changes: [entity('i1', 2, item('Milk', 'Dairy'))], cursor: 2 });
    };
    await engine.sync();
    expect(round).toBe(2);
    expect(store.get('i1')).toEqual(item('Milk', 'Dairy'));
    expect(store.pendingCount).toBe(0);
  });

  it('re-applies pending ops on top of server changes', async () => {
    // The server knows the item; we rename it locally but haven't synced yet.
    handler = () => response({ changes: [entity('i1', 1, item('Milk'))], cursor: 1 });
    await engine.sync();
    store.commit([op('i1', { type: 'set_item', value: { type: 'name', value: 'Oat milk' } })]);
    // Someone else changed the category; it arrives while our rename is pending.
    expect(store.get('i1')).toEqual(item('Oat milk'));
    handler = (req) => {
      expect(req.ops).toHaveLength(1);
      return response({ changes: [entity('i1', 2, item('Milk', 'Dairy')), entity('i1', 3, item('Oat milk', 'Dairy'))], cursor: 3 });
    };
    await engine.sync();
    expect(store.get('i1')).toEqual(item('Oat milk', 'Dairy'));
  });

  it('removes a rejected create and reports it', async () => {
    store.commit([op('l1', { type: 'create', value: { type: 'list', value: { name: ' ' } } })]);
    handler = () => response({ rejected: [{ index: 0, entity_id: 'l1', code: RejectCode.Validation, message: 'name must not be empty' }] });
    await engine.sync();
    expect(store.get('l1')).toBeUndefined();
    expect(store.pendingCount).toBe(0);
    expect(rejections.map((r) => r.code)).toEqual([RejectCode.Validation]);
  });

  it('falls back to server state for a stale op', async () => {
    handler = () => response({ changes: [entity('i1', 1, item('Milk', 'Dairy'))], cursor: 1 });
    await engine.sync();
    store.commit([op('i1', { type: 'set_item', value: { type: 'category_id', value: 'Drinks' } })]);
    expect(store.get('i1')).toEqual(item('Milk', 'Drinks'));
    // The server ignored the op as stale (someone wrote a newer value already): no change.
    handler = () => response({ cursor: 1 });
    await engine.sync();
    expect(store.get('i1')).toEqual(item('Milk', 'Dairy'));
  });

  it('removes deleted entities', async () => {
    handler = () => response({ changes: [entity('i1', 1, item('Milk'))], cursor: 1 });
    await engine.sync();
    handler = () => response({ changes: [entity('i1', 2, item('Milk'), true)], cursor: 2 });
    await engine.sync();
    expect(store.get('i1')).toBeUndefined();
    expect(store.serverState('i1')).toBeUndefined();
  });

  it('keeps the optimistic overlay until the last page', async () => {
    store.commit([op('i1', { type: 'create', value: item('Milk', 'Dairy') })]);
    let page = 0;
    handler = (req) => {
      page++;
      if (page === 1) {
        expect(req.ops).toHaveLength(1);
        return response({ changes: [entity('x', 1, item('Eggs'))], cursor: 1, hasMore: true });
      }
      // Mid-sync: our item is still shown with its optimistic value.
      expect(store.get('i1')).toEqual(item('Milk', 'Dairy'));
      expect(req.ops).toHaveLength(0);
      expect(req.since).toBe(1);
      return response({ changes: [entity('i1', 2, item('Milk', 'Dairy'))], cursor: 2 });
    };
    await engine.sync();
    expect(page).toBe(2);
    expect(store.pendingCount).toBe(0);
    expect(store.get('x')).toEqual(item('Eggs'));
  });

  it('keeps the outbox when a request fails', async () => {
    store.commit([op('i1', { type: 'create', value: item('Milk') })]);
    handler = () => {
      throw new Error('offline');
    };
    await expect(engine.sync()).rejects.toThrow('offline');
    expect(store.pendingCount).toBe(1);
    expect(store.hasUnsent()).toBe(true);
    handler = (req) => {
      expect(req.ops).toHaveLength(1);
      return response({ changes: [entity('i1', 1, item('Milk'))] });
    };
    await engine.sync();
    expect(store.pendingCount).toBe(0);
  });

  it('wipes synced data on a full resync but keeps the outbox', async () => {
    handler = () => response({ changes: [entity('old', 5, item('Old')), entity('i1', 6, item('Milk'))], cursor: 6 });
    await engine.sync();
    // Offline edit, then the server turns out to have been restored from a backup.
    handler = () => {
      throw new Error('offline');
    };
    store.commit([op('i1', { type: 'set_item', value: { type: 'category_id', value: 'Dairy' } })]);
    await expect(engine.sync()).rejects.toThrow();
    handler = (req) => {
      expect(req.since).toBe(6);
      return response({ changes: [entity('i1', 2, item('Milk'))], cursor: 2, fullResync: true });
    };
    await engine.sync();
    expect(store.get('old')).toBeUndefined();
    expect(store.cursor).toBe(2);
    expect(store.pendingCount).toBe(0);
    expect(store.get('i1')).toEqual(item('Milk'));
  });

  it('re-applies queued ops after a full resync', async () => {
    handler = () => response({ changes: [entity('old', 5, item('Old')), entity('i1', 6, item('Milk'))], cursor: 6 });
    await engine.sync();
    handler = (req) =>
      // Page 1 of the resync: our op isn't reflected yet.
      req.since === 6
        ? response({ changes: [entity('i1', 1, item('Milk'))], cursor: 1, hasMore: true, fullResync: true })
        : response({ changes: [entity('i1', 2, item('Milk', 'Dairy'))], cursor: 2 });
    store.commit([op('i1', { type: 'set_item', value: { type: 'category_id', value: 'Dairy' } })]);
    await engine.sync();
    expect(store.get('old')).toBeUndefined();
    expect(store.get('i1')).toEqual(item('Milk', 'Dairy'));
  });

  it('merges local items through aliases', async () => {
    // The server already has "Milk" as T. We create our own "milk" (A) and add it to a list.
    handler = () => response({ changes: [entity('T', 1, item('Milk')), entity('L', 2, { type: 'list', value: { name: 'Groceries' } })], cursor: 2 });
    await engine.sync();
    store.commit([op('A', { type: 'create', value: item('milk') }), op('c1', { type: 'create', value: contribution('A') })]);
    let round = 0;
    handler = (req) => {
      round++;
      if (round === 1) {
        // A second contribution is added while the first batch is in flight.
        store.commit([op('c2', { type: 'create', value: contribution('A') })]);
        return response({ changes: [entity('c1', 4, contribution('T'))], aliases: [{ alias_id: 'A', target_id: 'T', seq: 3 }], cursor: 4 });
      }
      // The queued op was rewritten to the merged item.
      const create = req.ops![0].action;
      expect(req.ops).toHaveLength(1);
      expect(create.type === 'create' && create.value.type === 'contribution' && create.value.value.item_id).toBe('T');
      return response({ changes: [entity('c2', 5, contribution('T'))], cursor: 5 });
    };
    await engine.sync();
    expect(store.get('A')).toBeUndefined();
    expect(store.get('c1')).toEqual(contribution('T'));
    expect(store.get('c2')).toEqual(contribution('T'));
  });

  it('shows a merged item at once, before the queued op is sent', async () => {
    handler = () => response({ changes: [entity('T', 1, item('Milk'))], cursor: 1 });
    await engine.sync();
    store.commit([op('A', { type: 'create', value: item('milk') })]);
    let round = 0;
    handler = () => {
      round++;
      if (round === 1) {
        store.commit([op('c2', { type: 'create', value: contribution('A') })]);
        return response({ aliases: [{ alias_id: 'A', target_id: 'T', seq: 2 }], cursor: 2 });
      }
      // While the second request runs, the queued contribution already points at T.
      expect(store.get('c2')).toEqual(contribution('T'));
      return response({ changes: [entity('c2', 3, contribution('T'))], cursor: 3 });
    };
    await engine.sync();
    expect(store.get('A')).toBeUndefined();
  });

  it('sets purchased_by optimistically on check-off', async () => {
    const c: EntityData = { type: 'contribution', value: { list_id: 'L', item_id: 'I', purchased: false, archived: false } };
    handler = () => response({ changes: [entity('c', 1, c)], cursor: 1 });
    await engine.sync();
    store.commit([op('c', { type: 'set_contribution', value: { type: 'purchased', value: true } })]);
    const v = store.get('c');
    expect(v?.type === 'contribution' && [v.value.purchased, v.value.purchased_by]).toEqual([true, 'me']);
  });

  it('runs again when asked while a sync is running', async () => {
    let release!: () => void;
    let calls = 0;
    handler = async () => {
      calls++;
      if (calls === 1) await new Promise<void>((r) => (release = r));
      return response({ cursor: calls });
    };
    const first = engine.sync();
    await Promise.resolve();
    const second = engine.sync();
    release();
    await Promise.all([first, second]);
    expect(calls).toBe(2);
    expect(store.cursor).toBe(2);
  });

  it('notifies subscribers on every change', async () => {
    let n = 0;
    store.subscribe(() => n++);
    store.commit([op('i1', { type: 'create', value: item('Milk') })]);
    await engine.sync();
    expect(n).toBe(2);
    expect(requests).toHaveLength(1);
  });
});

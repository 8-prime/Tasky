import { Api, ApiError, IncompatibleError, type Compatibility } from './api/http';
import {
  ErrorCode,
  LiveEventKind,
  Role,
  type AuthResponse,
  type HouseholdDetails,
  type CreateMealShareRequest,
  type InviteResponse,
  type MealShareResponse,
  type RedeemMealShareRequest,
  type RedeemMealShareResponse,
  type Member,
  type MeResponse,
  type ReceiptDraft,
  type ReceiptModel,
  type ReceiptProviderSettings,
  type ReceiptProviderTestResult,
  type UpdateReceiptProviderRequest,
  type SyncRequest,
  type SyncResponse,
} from './api/tasky-api';
import type { ApiToken, CreateApiTokenResponse, Session as ApiSession } from './api/tasky-api';
import { snapshot, type Snapshot } from './data';
import { Repository, type Undo } from './repo';
import { deviceName, loadSession, saveSession, sessionFrom, type Session } from './session';
import { Hlc } from './sync/hlc';
import { LiveConnection, liveUrl } from './sync/live';
import { LocalStore } from './sync/localStore';
import { SyncEngine } from './sync/syncEngine';
import { toasts, type Toast } from './toasts.svelte';

const EDIT_DEBOUNCE_MS = 300;
const PERIODIC_MS = 2 * 60_000;
const MAX_RETRY_MS = 60_000;


/** A readable message for anything a request can throw. */
export function errorMessage(e: unknown): string {
  if (e instanceof IncompatibleError) {
    return e.compatibility === 'app_outdated'
      ? 'Tasky on the server was updated. Reload the page to continue.'
      : 'The server runs an older version of Tasky than this web app needs.';
  }
  if (e instanceof ApiError) {
    switch (e.code) {
      case ErrorCode.InvalidCredentials:
        return 'Wrong username or password.';
      case ErrorCode.InvalidSetupToken:
        return 'That household creation token isn’t valid. The server logs the current one at startup and after each use.';
      case ErrorCode.InvalidInvite:
        return 'This invite code is unknown, already used or expired.';
      case ErrorCode.InvalidShareCode:
        return 'This share code is unknown or expired, or the recipe was deleted.';
      case ErrorCode.UsernameTaken:
        return 'That username is already taken.';
      default:
        return e.status === 0 ? e.message : `The server said: ${e.message}`;
    }
  }
  return e instanceof Error ? e.message : String(e);
}

/**
 * The signed-in app: session, the in-memory store and its sync, the live socket, and the
 * household's members. One instance for the page.
 */
class App {
  session = $state<Session | undefined>(loadSession());
  /** Bumped whenever the store changes, so views re-read [db]. */
  private rev = $state(0);
  household = $state<HouseholdDetails | undefined>(undefined);
  /** True once the first full sync after sign-in finished. */
  loaded = $state(false);
  syncing = $state(false);
  /** Message of the last failed sync, cleared by the next successful one. */
  syncError = $state<string | undefined>(undefined);
  live = $state(false);
  compatibility = $state<Compatibility>('unknown');
  /** Shown on the sign-in screen after the session ended elsewhere. */
  signedOutReason = $state<string | undefined>(undefined);
  pending = $state(0);
  lastSyncAt = $state<number | undefined>(undefined);
  /** Bumped when sessions or API tokens may have been revoked (password change), so lists reload. */
  accessRevision = $state(0);

  readonly api: Api;
  readonly store: LocalStore;
  readonly hlc: Hlc;
  readonly engine: SyncEngine;
  readonly repo: Repository;
  private readonly liveConn: LiveConnection;
  private syncTimer: ReturnType<typeof setTimeout> | undefined;
  private periodic: ReturnType<typeof setInterval> | undefined;
  private retryMs = 5_000;

  constructor() {
    this.api = new Api({
      onUnauthorized: () => this.signOutLocally('Your session has ended. Sign in again.'),
      onCompatibility: (c) => {
        this.compatibility = c;
        if (c === 'ok') {
          this.requestSync();
          this.liveConn?.kick();
        }
      },
    });
    this.store = new LocalStore(() => this.session?.user.id);
    this.store.subscribe(() => {
      this.rev = this.store.revision;
      this.pending = this.store.pendingCount;
    });
    // A fresh node id per page load: nothing is persisted, so HLCs can't collide with an
    // earlier load of this page that used the same id.
    this.hlc = new Hlc(Hlc.randomNodeId());
    this.engine = new SyncEngine(
      this.store,
      this.hlc,
      () => (this.session ? { householdId: this.session.household.id, api: (hid, req) => this.syncRequest(hid, req) } : undefined),
      (r) => this.toast(`The server refused a change: ${r.message}`, 'error'),
    );
    this.repo = new Repository(this.store, this.hlc, () => this.requestSync(EDIT_DEBOUNCE_MS));
    this.liveConn = new LiveConnection({
      url: () => (this.session ? liveUrl(this.session.household.id) : undefined),
      token: () => this.session?.token,
      // Like the app: hold off only while versions are known not to fit.
      allowed: () => this.compatibility !== 'app_outdated' && this.compatibility !== 'server_outdated',
      onConnected: (c) => (this.live = c),
      onEvent: (e) => {
        if (e.kind === LiveEventKind.HouseholdChanged) void this.refreshHousehold();
        else if (e.cursor > this.store.cursor) {
          this.engine.knownServerCursor = e.cursor;
          this.requestSync();
        }
      },
      // The socket can't tell us why it was refused; a normal request can (401 signs out).
      onRepeatedFailure: () => void this.refreshMe().catch(() => {}),
    });

    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible' && this.session) {
        this.requestSync();
        this.liveConn.kick();
      }
    });
    window.addEventListener('online', () => {
      if (!this.session) return;
      this.requestSync();
      this.liveConn.kick();
    });
    window.addEventListener('beforeunload', (e) => {
      if (this.session && this.store.pendingCount > 0) e.preventDefault();
    });
    if (this.session) this.start();
  }

  /** Everything the UI shows, derived from the store. Reading it subscribes to changes. */
  get db(): Snapshot {
    void this.rev;
    return snapshot(this.store);
  }

  get me(): string | undefined {
    return this.session?.user.id;
  }

  get members(): Member[] {
    return this.household?.members ?? [];
  }

  /** The signed-in user created the household (and may set up receipt scanning). */
  get isOwner(): boolean {
    return this.household?.members.find((m) => m.user_id === this.me)?.role === Role.Owner;
  }

  /** A member's display name; deleted accounts show as "Someone". */
  name(userId: string | undefined): string {
    if (!userId) return 'Someone';
    return this.household?.members.find((m) => m.user_id === userId)?.display_name ?? 'Someone';
  }

  toast(text: string, kind: Toast['kind'] = 'info') {
    toasts.show(text, kind);
  }

  /**
   * Destructive edits happen at once (no confirmation) and are offered for undoing here. The edit
   * is already committed, so nothing is lost if the page closes; undoing writes the old state
   * back with newer clocks (see [Repository.undo]). [onUndone] runs after the undo.
   */
  offerUndo(text: string, undo: Undo | undefined, onUndone?: () => void) {
    if (!undo) return;
    toasts.offerUndo(text, () => {
      this.repo.undo(undo);
      onUndone?.();
    });
  }

  // ---------- auth ----------

  private async authenticate(path: string, body: object): Promise<void> {
    const res = await this.api.request<AuthResponse>('POST', path, { ...body, device_name: deviceName() }, false);
    const session = sessionFrom(res);
    this.store.wipe();
    this.session = session;
    this.signedOutReason = undefined;
    saveSession(session);
    this.start();
  }

  login(username: string, password: string) {
    return this.authenticate('/auth/login', { username: username.trim(), password });
  }

  createHousehold(setupToken: string, householdName: string, username: string, displayName: string, password: string) {
    return this.authenticate('/auth/create-household', {
      setup_token: setupToken.trim(),
      household_name: householdName.trim(),
      username: username.trim(),
      display_name: displayName.trim(),
      password,
    });
  }

  join(inviteCode: string, username: string, displayName: string, password: string) {
    return this.authenticate('/auth/join', {
      invite_code: inviteCode.trim(),
      username: username.trim(),
      display_name: displayName.trim(),
      password,
    });
  }

  /** Signs out on the server too (best effort), then forgets everything here. */
  async logout() {
    try {
      await this.api.request('POST', '/auth/logout');
    } catch {
      // Signed out locally either way.
    }
    this.signOutLocally(undefined);
  }

  private signOutLocally(reason: string | undefined) {
    if (!this.session) return;
    this.stop();
    this.session = undefined;
    saveSession(undefined);
    this.api.token = undefined;
    this.store.wipe();
    this.household = undefined;
    this.loaded = false;
    this.syncError = undefined;
    this.signedOutReason = reason;
  }

  // ---------- lifecycle ----------

  private start() {
    const s = this.session;
    if (!s) return;
    this.api.token = s.token;
    this.loaded = false;
    this.loadSelectedStore();
    void this.refreshMe().catch(() => {});
    void this.refreshHousehold();
    this.requestSync();
    this.liveConn.start();
    clearInterval(this.periodic);
    this.periodic = setInterval(() => {
      if (document.visibilityState === 'visible') this.requestSync();
    }, PERIODIC_MS);
  }

  private stop() {
    this.liveConn.stop();
    clearInterval(this.periodic);
    clearTimeout(this.syncTimer);
    this.syncTimer = undefined;
  }

  private syncRequest(hid: string, req: SyncRequest): Promise<SyncResponse> {
    return this.api.request<SyncResponse>('POST', `/households/${hid}/sync`, req);
  }

  /** Asks for a sync soon. Local edits pass a short debounce so quick clicks go out together. */
  requestSync(debounceMs = 0) {
    if (!this.session) return;
    clearTimeout(this.syncTimer);
    this.syncTimer = setTimeout(() => void this.syncNow(), debounceMs);
  }

  async syncNow(): Promise<void> {
    if (!this.session) return;
    clearTimeout(this.syncTimer);
    this.syncTimer = undefined;
    this.syncing = true;
    try {
      if (await this.engine.sync()) {
        this.loaded = true;
        this.syncError = undefined;
        this.lastSyncAt = Date.now();
        this.retryMs = 5_000;
      }
    } catch (e) {
      this.syncError = errorMessage(e);
      if (e instanceof IncompatibleError) return; // resumes when versions fit (onCompatibility)
      if (e instanceof ApiError && e.status === 401) return;
      // Network trouble or a server error: try again with backoff.
      this.syncTimer = setTimeout(() => void this.syncNow(), this.retryMs);
      this.retryMs = Math.min(this.retryMs * 2, MAX_RETRY_MS);
    } finally {
      this.syncing = this.engine.busy;
      this.pending = this.store.pendingCount;
    }
  }

  // ---------- account & household ----------

  private hid(): string {
    if (!this.session) throw new Error('Not signed in');
    return this.session.household.id;
  }

  async refreshMe(): Promise<void> {
    const me = await this.api.request<MeResponse>('GET', '/me');
    this.updateSession(me.user, me.households.find((h) => h.id === this.session?.household.id) ?? me.households[0]);
  }

  private updateSession(user = this.session?.user, household = this.session?.household) {
    if (!this.session || !user || !household) return;
    this.session = { ...this.session, user, household };
    saveSession(this.session);
  }

  async refreshHousehold(): Promise<void> {
    if (!this.session) return;
    try {
      const details = await this.api.request<HouseholdDetails>('GET', `/households/${this.hid()}`);
      this.household = details;
      this.updateSession(undefined, details.household);
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 401)) console.warn('household refresh failed', e);
    }
  }

  async renameHousehold(name: string): Promise<void> {
    this.household = await this.api.request<HouseholdDetails>('PATCH', `/households/${this.hid()}`, { name: name.trim() });
    this.updateSession(undefined, this.household.household);
  }

  createInvite(): Promise<InviteResponse> {
    return this.api.request<InviteResponse>('POST', `/households/${this.hid()}/invites`);
  }

  // ---------- receipt scanning ----------

  receiptProvider(): Promise<ReceiptProviderSettings> {
    return this.api.request<ReceiptProviderSettings>('GET', `/households/${this.hid()}/receipt-provider`);
  }

  receiptModels(): Promise<ReceiptModel[]> {
    return this.api.request<ReceiptModel[]>('GET', `/households/${this.hid()}/receipt-provider/models`);
  }

  /** Sets up (or changes) receipt scanning, then reloads the household for `receipt_scanning`. */
  async setReceiptProvider(req: UpdateReceiptProviderRequest): Promise<ReceiptProviderSettings> {
    const settings = await this.api.request<ReceiptProviderSettings>('PUT', `/households/${this.hid()}/receipt-provider`, req);
    void this.refreshHousehold();
    return settings;
  }

  async removeReceiptProvider(): Promise<void> {
    await this.api.request('DELETE', `/households/${this.hid()}/receipt-provider`);
    void this.refreshHousehold();
  }

  testReceiptProvider(): Promise<ReceiptProviderTestResult> {
    return this.api.request<ReceiptProviderTestResult>('POST', `/households/${this.hid()}/receipt-provider/test`);
  }

  /** Reads a receipt photo (a JPEG) into a draft; nothing is saved. Takes seconds, up to minutes. */
  parseReceipt(photo: Blob, signal?: AbortSignal): Promise<ReceiptDraft> {
    return this.api.upload<ReceiptDraft>(`/households/${this.hid()}/receipts/parse`, photo, 'image/jpeg', signal);
  }

  /** The meal's recipe as a cookbook-style PDF, scaled to `servings`. */
  async mealPdf(mealId: string, servings: number): Promise<Blob> {
    // The server renders what it has: send recent edits first.
    await this.syncNow();
    return this.api.download(`/households/${this.hid()}/meals/${mealId}/pdf?servings=${servings}`);
  }

  /** A code another household on this server can redeem for a copy of the meal. */
  async shareMeal(mealId: string): Promise<MealShareResponse> {
    // A meal created a moment ago must have reached the server to be shared.
    await this.syncNow();
    const body: CreateMealShareRequest = { meal_id: mealId };
    return this.api.request<MealShareResponse>('POST', `/households/${this.hid()}/meal-shares`, body);
  }

  /** Copies a shared meal into this household, then syncs so the copy is here to open. */
  async redeemMealShare(code: string): Promise<RedeemMealShareResponse> {
    const body: RedeemMealShareRequest = { code: code.trim() };
    const res = await this.api.request<RedeemMealShareResponse>('POST', `/households/${this.hid()}/meal-shares/redeem`, body);
    await this.syncNow();
    return res;
  }

  async updateDisplayName(name: string): Promise<void> {
    const me = await this.api.request<MeResponse>('PATCH', '/me', { display_name: name.trim() });
    this.updateSession(me.user);
    await this.refreshHousehold();
  }

  async changePassword(current: string, next: string): Promise<void> {
    await this.api.request('POST', '/me/password', { current_password: current, new_password: next });
    this.accessRevision++;
  }

  sessions(): Promise<ApiSession[]> {
    return this.api.request<ApiSession[]>('GET', '/sessions');
  }

  async revokeSession(id: string): Promise<void> {
    await this.api.request('DELETE', `/sessions/${id}`);
  }

  /** The signed-in user's API tokens, newest first. Only a device session may manage them. */
  apiTokens(): Promise<ApiToken[]> {
    return this.api.request<ApiToken[]>('GET', '/tokens');
  }

  /** Creates an API token; the response is the only time its secret is shown. */
  createApiToken(name: string, readOnly: boolean): Promise<CreateApiTokenResponse> {
    return this.api.request<CreateApiTokenResponse>('POST', '/tokens', { name: name.trim(), read_only: readOnly });
  }

  async revokeApiToken(id: string): Promise<void> {
    await this.api.request('DELETE', `/tokens/${id}`);
  }

  async deleteAccount(password: string): Promise<void> {
    await this.api.request('POST', '/me/delete', { password });
    this.signOutLocally('Your account was deleted.');
  }

  // ---------- device settings ----------

  private storeKey() {
    return `tasky.store.${this.session?.household.id}`;
  }

  /** The store this browser is shopping in. Kept on the device only, like on the phones. */
  selectedStoreId = $state<string | undefined>(undefined);

  loadSelectedStore() {
    this.selectedStoreId = localStorage.getItem(this.storeKey()) ?? undefined;
  }

  selectStore(id: string | undefined) {
    this.selectedStoreId = id;
    if (id) localStorage.setItem(this.storeKey(), id);
    else localStorage.removeItem(this.storeKey());
  }
}

export const app = new App();

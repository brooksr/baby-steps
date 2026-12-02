import Dexie, { type Table } from 'dexie';
import type { BootstrapData, MutationCommand, MutationResult, RecordCollection } from '../domain/internalApi';
import type { CareEvent, TrackerExport } from '../domain/types';

export class InternalRequestError extends Error {
  constructor(readonly status: number, readonly code: string) { super(code.replace(/_/g,' ')); this.name = 'InternalRequestError'; }
}
export const INTERNAL_API = import.meta.env.VITE_INTERNAL_API?.replace(/\/+$/, '') as string | undefined;
export function internalCacheName(api: string, accountId: string, familyId: string) {
  const url = new URL(api, window.location.origin);
  return `babysteps-internal-${encodeURIComponent(url.href)}-${encodeURIComponent(accountId)}-${encodeURIComponent(familyId)}`;
}
export async function internalRequest<T>(api: string, path: string, body?: unknown, accountId?: string): Promise<T> {
  const csrf = document.cookie.split(';').map((part) => part.trim()).find((part) => part.startsWith('__Host-babysteps-csrf='))?.slice('__Host-babysteps-csrf='.length);
  const response = await fetch(`${api}${path}`, { body: body === undefined ? undefined : JSON.stringify(body), credentials: 'same-origin',
    headers: { ...(accountId ? { 'X-Babysteps-Account':accountId } : {}), ...(body === undefined ? {} : { 'Content-Type':'application/json', ...(csrf ? { 'X-Babysteps-CSRF':csrf } : {}) }) }, method: body === undefined ? 'GET':'POST' });
  const result = await response.json();
  if (!response.ok) throw new InternalRequestError(response.status, result.error ?? 'request_failed');
  return result as T;
}
export interface QueuedMutation { command: MutationCommand; error?: string; order?: number; queuedAt?: string }
class InternalCache extends Dexie {
  bootstrap!: Table<{ id: string; value: BootstrapData }, string>;
  outbox!: Table<QueuedMutation, number>;
  constructor(name: string) { super(name); this.version(1).stores({ bootstrap: 'id', outbox: '++order' }); }
}
export type ConflictDecision = 'rebase' | 'stop' | 'superseded';
/**
 * Decides a 409 without a person (Android's `InternalProtocol.resolveConflict`). A record last written
 * by this client conflicts only with itself — its stored revision was stale — so the change goes again
 * on top. Otherwise the later edit wins; with nothing to compare, the change waits for review.
 */
export function resolveConflict(input: { changedAt?: string; current?: number; own?: number; serverUpdatedAt?: string }): ConflictDecision {
  if (input.current !== undefined && input.own === input.current) return 'rebase';
  const theirs = input.serverUpdatedAt ? Date.parse(input.serverUpdatedAt) : NaN;
  if (Number.isNaN(theirs)) return 'stop';
  const ours = input.changedAt ? Date.parse(input.changedAt) : NaN;
  return !Number.isNaN(ours) && ours >= theirs ? 'rebase' : 'superseded';
}
/** Revisions only grow, so a read that left before a write landed must not lower what that write recorded. */
export function mergeRevisions(local: Record<string,number> | undefined, fresh: Record<string,number>) {
  const merged = { ...fresh };
  for (const [key,revision] of Object.entries(local ?? {})) if (revision > (merged[key] ?? -1)) merged[key] = revision;
  return merged;
}
function collection(data: TrackerExport, name: RecordCollection): Array<Record<string,unknown>> {
  if (name === 'nursery') return [];
  const rows = name === 'profiles' ? data.profiles ?? [data.profile] : data[name] ?? [];
  return rows as unknown as Array<Record<string,unknown>>;
}
function apply(data: BootstrapData, command: MutationCommand, result?: MutationResult, queuedAt = new Date().toISOString()) {
  const rows = collection(data.data, command.collection);
  const at = rows.findIndex((row) => row.id === command.id);
  const previous = at < 0 ? {} : rows[at];
  let payload = result?.payload ?? { ...previous, ...command.patch, createdAt:previous.createdAt ?? command.patch?.createdAt ?? queuedAt,id:command.id,syncState:'local',updatedAt:queuedAt };
  if (!result) {
    for (const [key,value] of Object.entries(payload)) if (value === null) delete payload[key];
    if (command.action === 'archive') payload = { ...payload, archivedAt: new Date().toISOString() };
    if (command.action === 'restore') delete payload.archivedAt;
  }
  if (command.action === 'remove') { if (at >= 0) rows.splice(at,1); }
  else if (at < 0) rows.push(payload); else rows[at] = payload;
  if (command.collection === 'profiles') { data.data.profiles = rows as unknown as BootstrapData['data']['profiles']; if (data.data.profile.id === command.id) data.data.profile = payload as unknown as BootstrapData['data']['profile']; }
  if (command.collection === 'events') data.data.events = rows as unknown as CareEvent[];
  if (command.collection === 'shopping') data.data.shopping = rows as unknown as TrackerExport['shopping'];
  if (command.collection === 'tasks') data.data.tasks = rows as unknown as TrackerExport['tasks'];
  if (command.collection === 'events' && payload.type === 'birth' && command.action === 'save' && !result) {
    const child = data.data.profiles?.find((p) => p.id === payload.babyId);
    if (child) child.birthDate = String(payload.startedAt).slice(0,10);
  }
  if (result) {
    data.revisions[`${command.collection}:${command.id}`] = result.revision;
    for (const related of result.related ?? []) apply(data,{ action:'save',collection:related.collection,expectedRevision:0,id:related.id,operationId:command.operationId },related);
  }
}
export class InternalClient {
  private cache: InternalCache;
  private syncing: Promise<void> | undefined;
  /** Revisions this client's own writes produced this session: a conflict with one is never another device. */
  private own = new Map<string,number>();
  private closed = false;
  constructor(readonly api: string, readonly accountId: string, readonly familyId: string) { this.cache = new InternalCache(internalCacheName(api,accountId,familyId)); }
  async state() {
    const saved = await this.cache.bootstrap.get('current');
    const queue = await this.cache.outbox.orderBy('order').toArray();
    if (!saved) return { data: undefined, queue };
    const data = structuredClone(saved.value);
    for (const op of queue) apply(data, op.command,undefined,op.queuedAt);
    return { data, queue };
  }
  async bootstrap() {
    const value = await internalRequest<BootstrapData>(this.api, `/families/${encodeURIComponent(this.familyId)}/bootstrap`,undefined,this.accountId);
    if (value.accountId !== this.accountId || value.familyId !== this.familyId) throw new Error('Account or family changed. Sign in again.');
    await this.cache.transaction('rw', this.cache.bootstrap, async () => {
      const saved = await this.cache.bootstrap.get('current');
      if (saved?.value.accountId === value.accountId && saved.value.familyId === value.familyId) value.revisions = mergeRevisions(saved.value.revisions,value.revisions);
      await this.cache.bootstrap.put({ id: 'current', value });
    });
    return value;
  }
  async queue(collectionName: RecordCollection, id: string, action: MutationCommand['action'], patch?: Record<string,unknown>) {
    await this.cache.transaction('rw', this.cache.bootstrap, this.cache.outbox, async () => {
      const saved = await this.cache.bootstrap.get('current'); if (!saved) throw new Error('Connect before recording the first entry.');
      const key = `${collectionName}:${id}`;
      const queued = (await this.cache.outbox.toArray()).filter((op) => op.command.id === id && op.command.collection === collectionName);
      const births = collectionName === 'profiles' ? (await this.cache.outbox.toArray()).filter((op) => op.command.collection === 'events' && op.command.action === 'save' && op.command.patch?.type === 'birth' && op.command.patch?.babyId === id).length : 0;
      const expectedRevision = (saved.value.revisions[key] ?? 0) + queued.length + births;
      const command: MutationCommand = { action, collection: collectionName, expectedRevision, id, operationId: crypto.randomUUID(),
        ...(patch ? { patch: JSON.parse(JSON.stringify({ ...patch,id },(key,value) =>
          value === undefined && ['archivedAt','familyId'].includes(key) ? undefined : value === undefined ? null : value)) } : {}) };
      await this.cache.outbox.add({ command,queuedAt:new Date().toISOString() });
    });
  }
  /** Explicit refresh repairs the local baseline even when its cursor is current. */
  async refresh() {
    if (this.closed) return;
    await this.sync();
    if (!this.closed) await this.bootstrap();
  }
  async sync() {
    if (this.syncing) return this.syncing;
    this.syncing = this.flush().finally(() => { this.syncing = undefined; });
    return this.syncing;
  }
  /**
   * Sends the outbox in order. A conflict is settled by `resolveConflict` — sent again on top of the
   * latest version, or left for review when another device's later edit wins — and a change left for
   * review holds only the later changes to that same record, never the rest of the queue.
   */
  private async flush() {
    const held = new Set<string>(); const rebased = new Set<string>(); let failure: unknown;
    for (let row of await this.cache.outbox.orderBy('order').toArray()) {
      if (this.closed) return;
      const key = `${row.command.collection}:${row.command.id}`;
      if (row.error || held.has(key)) { held.add(key); continue; }
      for (;;) {
        try {
          const result = await internalRequest<MutationResult>(this.api, `/families/${encodeURIComponent(this.familyId)}/mutations`, row.command,this.accountId);
          if (this.closed) return;
          this.own.set(key,result.revision);
          for (const related of result.related ?? []) this.own.set(`${related.collection}:${related.id}`,related.revision);
          await this.cache.transaction('rw', this.cache.bootstrap, this.cache.outbox, async () => {
            const saved = await this.cache.bootstrap.get('current');
            if (saved) { apply(saved.value,row.command,result); await this.cache.bootstrap.put(saved); }
            await this.cache.outbox.delete(row.order!);
          });
          break;
        } catch (error) {
          if (!(error instanceof InternalRequestError) || ![400,403,404,409].includes(error.status)) throw error;
          let decision: ConflictDecision = 'stop';
          if (error.status === 409 && !rebased.has(row.command.operationId)) {
            try {
              const latest = await this.bootstrap();
              const record = collection(latest.data,row.command.collection).find((item) => item.id === row.command.id);
              decision = resolveConflict({ changedAt:row.queuedAt,current:latest.revisions[key],own:this.own.get(key),serverUpdatedAt:typeof record?.updatedAt === 'string' ? record.updatedAt : undefined });
              if (decision === 'rebase') {
                row = { ...row,command:{ ...row.command,expectedRevision:latest.revisions[key] ?? 0,operationId:crypto.randomUUID() } };
                rebased.add(row.command.operationId); await this.cache.outbox.put(row); continue;
              }
            } catch { decision = 'stop'; }
          }
          await this.cache.outbox.update(row.order!, { error: decision === 'superseded' ? 'superseded' : error.code });
          held.add(key); failure ??= error; break;
        }
      }
    }
    if (failure) { await this.bootstrap().catch(() => undefined); throw failure; }
    const saved = await this.cache.bootstrap.get('current');
    if (saved && saved.value.role === 'parent') {
      try {
        const changes = await internalRequest<{ changes: unknown[] }>(this.api, `/families/${encodeURIComponent(this.familyId)}/changes?cursor=${encodeURIComponent(JSON.stringify(saved.value.cursor))}`,undefined,this.accountId);
        if (!changes.changes.length) return;
      } catch (error) { if (!(error instanceof InternalRequestError) || error.status !== 410) throw error; }
    }
    await this.bootstrap();
  }
  async discard(order: number) { await this.cache.outbox.delete(order); await this.bootstrap(); }
  async retryWithLatest(order: number) {
    const latest = await this.bootstrap();
    const row = await this.cache.outbox.get(order); if (!row) return;
    const expectedRevision = latest.revisions[`${row.command.collection}:${row.command.id}`] ?? 0;
    await this.cache.outbox.put({ queuedAt:row.queuedAt,command: { ...row.command, expectedRevision, operationId: crypto.randomUUID() }, order });
  }
  close() { this.closed = true; this.cache.close(); }
}

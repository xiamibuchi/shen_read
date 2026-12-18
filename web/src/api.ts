import { beginRequest } from './request-progress';
import type { Page } from './types';
import { shenread } from './generated/lan.js';

const proto = shenread.lan.v1;
const protobufType = 'application/x-protobuf';
function pairRequest(path: string, body: unknown): Uint8Array {
  const type = path === 'pairing/request' ? proto.PairingRequest : proto.PairingTicket;
  return type.encode(type.fromObject(body as Record<string, unknown>)).finish();
}
function transferRequest(path: string, body: unknown): Uint8Array {
  const value = body as Record<string, unknown>;
  if (path === 'transfers/receive') return proto.TransferReceiveRequest.encode(proto.TransferReceiveRequest.fromObject(value)).finish();
  if (path === 'transfers/exports') return proto.TransferExportRequest.encode(proto.TransferExportRequest.fromObject(value)).finish();
  if (path.endsWith('/commit')) return proto.TransferCommitRequest.encode(proto.TransferCommitRequest.fromObject(value)).finish();
  return new Uint8Array();
}
function libraryRequest(path: string, body: unknown): Uint8Array {
  const value = body as Record<string, unknown>;
  if (path === 'library/groups/create') return proto.CreateLibraryGroupRequest.encode(proto.CreateLibraryGroupRequest.fromObject(value)).finish();
  if (path === 'library/book/update') return proto.UpdateLibraryBookRequest.encode(proto.UpdateLibraryBookRequest.fromObject(value)).finish();
  if (path === 'library/book/remove') return proto.RemoveLibraryBooksRequest.encode(proto.RemoveLibraryBooksRequest.fromObject(value)).finish();
  if (path === 'library/book/cover/commit') return proto.CoverCommitRequest.encode(proto.CoverCommitRequest.fromObject(value)).finish();
  return proto.GroupLibraryBooksRequest.encode(proto.GroupLibraryBooksRequest.fromObject(value)).finish();
}
const sourceProtoPaths = ['sources', 'sources/detail', 'sources/history', 'sources/save', 'sources/batch', 'sources/export', 'sources/import/preview', 'sources/import/commit', 'sources/check', 'sources/debug', 'sources/tasks/cancel'];
function sourceRequest(path: string, body: unknown): Uint8Array {
  const value = body as Record<string, unknown>;
  if (path === 'sources/save') return proto.SourceSaveRequest.encode(proto.SourceSaveRequest.fromObject(value)).finish();
  if (path === 'sources/batch') return proto.SourceBatchRequest.encode(proto.SourceBatchRequest.fromObject(value)).finish();
  if (path === 'sources/export') return proto.SourceExportRequest.encode(proto.SourceExportRequest.fromObject({ urls: value.urls === undefined ? undefined : { values: value.urls } })).finish();
  if (path === 'sources/import/commit') return proto.SourceImportCommitRequest.encode(proto.SourceImportCommitRequest.fromObject(value)).finish();
  if (path === 'sources/check') return proto.SourceCheckRequest.encode(proto.SourceCheckRequest.fromObject({ ...value, stages: value.stages === undefined ? undefined : { values: value.stages } })).finish();
  if (path === 'sources/debug') return proto.SourceDebugRequest.encode(proto.SourceDebugRequest.fromObject(value)).finish();
  if (path === 'sources/tasks/cancel') return proto.SourceTaskId.encode(proto.SourceTaskId.fromObject(value)).finish();
  return proto.SourceJson.encode(proto.SourceJson.fromObject(value)).finish();
}
function noteRequest(path: string, body: unknown): Uint8Array {
  const value = body as Record<string, unknown>;
  if (path === 'library/notes/create') return proto.CreateReadingNoteRequest.encode(proto.CreateReadingNoteRequest.fromObject(value)).finish();
  return proto.EditReadingNoteRequest.encode(proto.EditReadingNoteRequest.fromObject(value)).finish();
}
const isProgressPath = (path: string) => /^library\/[^/]+\/progress(?:\/(?:open|choose))?(?:\?.*)?$/.test(path);
function progressRequest(path: string, body: unknown): Uint8Array {
  const value = body as Record<string, unknown>;
  if (path.endsWith('/open')) return proto.OpenProgressRequest.encode(proto.OpenProgressRequest.fromObject(value)).finish();
  if (path.endsWith('/choose')) return proto.WebProgressChoice.encode(proto.WebProgressChoice.fromObject(value)).finish();
  return proto.WebProgressUpdate.encode(proto.WebProgressUpdate.fromObject(value)).finish();
}
function managementRequest(path: string, body: unknown): Uint8Array {
  const value = body as Record<string, unknown>;
  if (path === 'devices/rename') return proto.DeviceRenameRequest.encode(proto.DeviceRenameRequest.fromObject(value)).finish();
  if (path === 'devices/revoke-all') return proto.ConfirmRequest.encode(proto.ConfirmRequest.fromObject(value)).finish();
  if (path.startsWith('devices/')) return proto.DeviceIdRequest.encode(proto.DeviceIdRequest.fromObject(value)).finish();
  if (path === 'search/start') return proto.CatalogStartRequest.encode(proto.CatalogStartRequest.fromObject({ ...value, sourceUrls: value.sourceUrls === undefined ? undefined : { values: value.sourceUrls } })).finish();
  if (path === 'search/cancel') return proto.CatalogTaskId.encode(proto.CatalogTaskId.fromObject(value)).finish();
  return proto.CatalogSelection.encode(proto.CatalogSelection.fromObject(value)).finish();
}
async function responseValue(response: Response, path: string): Promise<any> {
  if ((response.headers.get('Content-Type') || '').includes(protobufType)) {
    const bytes = new Uint8Array(await response.arrayBuffer());
    const route = path.split('?')[0];
    if (!response.ok) return proto.ErrorResponse.toObject(proto.ErrorResponse.decode(bytes));
    if (path === 'pairing/request') return proto.PairingTicket.toObject(proto.PairingTicket.decode(bytes));
    if (path === 'pairing/result') return proto.PairingResult.toObject(proto.PairingResult.decode(bytes));
    if (path === 'auth/restore') return proto.RestoreResponse.toObject(proto.RestoreResponse.decode(bytes));
    if (path === 'library/session') return proto.LibrarySession.toObject(proto.LibrarySession.decode(bytes));
    if (path === 'library/groups') return proto.LibraryGroupList.decode(bytes).items.map(item => proto.LibraryGroup.toObject(proto.LibraryGroup.create(item), { longs: Number }));
    if (path === 'library/groups/create') return proto.LibraryGroup.toObject(proto.LibraryGroup.decode(bytes), { longs: Number });
    if (path.split('?')[0] === 'library/books') return proto.LibraryBookPage.toObject(proto.LibraryBookPage.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (path === 'library/book/update') return proto.LibraryBook.toObject(proto.LibraryBook.decode(bytes), { longs: Number, defaults: true });
    if (path === 'library/book/group' || path === 'library/book/remove') return proto.OperationResult.toObject(proto.OperationResult.decode(bytes));
    if (path === 'library/book/cover/commit') return proto.OperationResult.toObject(proto.OperationResult.decode(bytes));
    if (path.split('?')[0] === 'library/book/cover/preview') return proto.CoverPreview.toObject(proto.CoverPreview.decode(bytes));
    if (route === 'sources') return proto.SourcePage.toObject(proto.SourcePage.decode(bytes), { arrays: true, defaults: true });
    if (route === 'sources/detail' || route === 'sources/save') return proto.SourceDetail.toObject(proto.SourceDetail.decode(bytes), { defaults: true });
    if (route === 'sources/history') return proto.SourceHistory.toObject(proto.SourceHistory.decode(bytes), { defaults: true });
    if (route === 'sources/export') return proto.SourceJson.toObject(proto.SourceJson.decode(bytes), { defaults: true });
    if (route === 'sources/batch') return proto.OperationResult.toObject(proto.OperationResult.decode(bytes));
    if (route === 'sources/import/preview') return proto.SourceImportPreview.toObject(proto.SourceImportPreview.decode(bytes), { arrays: true, defaults: true });
    if (route === 'sources/import/commit') return proto.SourceImportReceipt.toObject(proto.SourceImportReceipt.decode(bytes));
    if (['sources/check', 'sources/debug', 'sources/tasks', 'sources/tasks/cancel'].includes(route)) {
      const task = proto.SourceTask.toObject(proto.SourceTask.decode(bytes), { longs: Number }) as { result?: Record<string, unknown> };
      if (task.result?.hasChecks) task.result.checks ||= [];
      if (task.result) delete task.result.hasChecks;
      return task;
    }
    if (route === 'library/notes') return proto.ReadingNotes.toObject(proto.ReadingNotes.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'library/notes/create' || route === 'library/notes/update') return proto.ReadingNote.toObject(proto.ReadingNote.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'library/notes/delete') return proto.OperationResult.toObject(proto.OperationResult.decode(bytes));
    if (isProgressPath(path)) return proto.WebProgressState.toObject(proto.WebProgressState.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'library/read') return proto.ReadingChapter.toObject(proto.ReadingChapter.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'library/search') return proto.BookSearchResult.toObject(proto.BookSearchResult.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'library/handoff') return proto.ReadingLocator.toObject(proto.ReadingLocator.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'library/epub/manifest') return proto.EpubManifest.toObject(proto.EpubManifest.decode(bytes), { arrays: true, defaults: true });
    if (route === 'capabilities') return proto.Capabilities.toObject(proto.Capabilities.decode(bytes), { longs: Number, arrays: true, defaults: true });
    if (route === 'devices') return proto.DeviceList.decode(bytes).items.map(item => proto.DeviceView.toObject(proto.DeviceView.create(item), { longs: Number, defaults: true }));
    if (route.startsWith('devices/')) return proto.DeviceOperationResult.toObject(proto.DeviceOperationResult.decode(bytes));
    if (route === 'search/start' || route === 'search/task' || route === 'search/cancel') return proto.CatalogTask.toObject(proto.CatalogTask.decode(bytes), { arrays: true, defaults: true });
    if (route === 'search/detail') return proto.CatalogHit.toObject(proto.CatalogHit.decode(bytes), { defaults: true });
    if (route === 'search/add') return proto.CatalogReceipt.toObject(proto.CatalogReceipt.decode(bytes), { defaults: true });
    if (path === 'transfers') return proto.TransferTaskList.decode(bytes).tasks.map(task => proto.TransferTask.toObject(proto.TransferTask.create(task), { longs: Number, arrays: true, defaults: true }));
    if (path.startsWith('transfers/')) return proto.TransferTask.toObject(proto.TransferTask.decode(bytes), { longs: Number, arrays: true, defaults: true });
    throw new ApiError('手机返回了未知的数据格式。', response.status);
  }
  return undefined;
}
export async function responseError(response: Response): Promise<string | undefined> {
  try { return (await responseValue(response, 'transfers'))?.error; } catch { return undefined; }
}
export async function coverPreviewResponse(response: Response): Promise<{ token: string; width: number; height: number }> {
  const value = await responseValue(response, 'library/book/cover/preview');
  if (!response.ok) throw new ApiError(value?.error || '封面处理失败，请重试。', response.status, value?.code);
  return value;
}

export class ApiError extends Error {
  constructor(message: string, public status: number, public code?: string) { super(message); }
}
let restoring: Promise<void> | undefined;
export async function restoreSession(resume = false): Promise<void> {
  if (!resume && restoring) return restoring;
  const work = (async () => {
    const controller = new AbortController(); const timer = setTimeout(() => controller.abort(), 15_000);
    try {
      const response = await fetch('/api/v1/auth/restore', { method: 'POST', credentials: 'same-origin',
        headers: { 'Content-Type': protobufType }, body: proto.RestoreRequest.encode({ resume }).finish().slice().buffer, cache: 'no-store', signal: controller.signal });
      const value = await responseValue(response, 'auth/restore');
      if (!response.ok) throw new ApiError(value.error || '恢复连接失败，请重新配对。', response.status, value.code);
    } finally { clearTimeout(timer); }
  })();
  if (!resume) restoring = work;
  try { await work; } finally { if (restoring === work) restoring = undefined; }
}
export async function authorizedFetch(path: string, options: RequestInit = {}): Promise<Response> {
  const finish = beginRequest();
  try {
    const request = () => fetch(`/api/v1/${path}`, { ...options, credentials: 'same-origin', cache: 'no-store' });
    let response = await request();
    if (response.status === 401 && !path.startsWith('pairing/') && !path.startsWith('auth/')) {
      await restoreSession();
      if (options.signal?.aborted) throw new DOMException('已取消', 'AbortError');
      response = await request();
    }
    return response;
  } finally { finish(); }
}
export async function api<T>(path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
  const finish = beginRequest();
  const controller = new AbortController();
  const abort = () => controller.abort();
  signal?.addEventListener('abort', abort, { once: true });
  if (signal?.aborted) controller.abort();
  const timer = setTimeout(abort, 30_000);
  try {
    const pairing = path === 'pairing/request' || path === 'pairing/result';
    const transfer = path.startsWith('transfers/');
    const group = ['library/groups/create', 'library/book/update', 'library/book/remove', 'library/book/group', 'library/book/cover/commit'].includes(path);
    const source = sourceProtoPaths.includes(path);
    const note = path.startsWith('library/notes/');
    const progress = isProgressPath(path);
    const handoff = path === 'library/handoff';
    const management = path.startsWith('devices/') || path.startsWith('search/');
    const response = await authorizedFetch(path, {
      method: body === undefined ? 'GET' : 'POST',
      headers: body === undefined ? {} : { 'Content-Type': protobufType },
      body: body === undefined ? undefined : pairing ? pairRequest(path, body).slice().buffer : transfer ? transferRequest(path, body).slice().buffer : group ? libraryRequest(path, body).slice().buffer : source ? sourceRequest(path, body).slice().buffer : note ? noteRequest(path, body).slice().buffer : progress ? progressRequest(path, body).slice().buffer : handoff ? proto.HandoffRequest.encode(proto.HandoffRequest.fromObject(body as Record<string, unknown>)).finish().slice().buffer : management ? managementRequest(path, body).slice().buffer : (() => { throw new Error('不支持的接口请求'); })(),
      credentials: 'same-origin', cache: 'no-store', signal: controller.signal,
    });
    const result = await responseValue(response, path);
    if (!response.ok) {
      const fallback = response.status === 403 ? '请求未通过校验，请从手机显示的网页地址重新打开。'
        : response.status === 401 ? '设备配对已失效，请检查手机上的配对记录。' : `请求失败（${response.status}），请重试。`;
      throw new ApiError(result?.error || fallback, response.status, result?.code);
    }
    if (result === undefined) throw new ApiError('手机返回的数据格式不正确，请确认应用版本。', response.status);
    return result as T;
  } catch (error) {
    if (signal?.aborted) throw error;
    if (error instanceof ApiError) throw error;
    throw new ApiError('暂时无法连接手机。请确认局域网服务仍已开启；已保存的配对不会被清除。', 0);
  } finally {
    finish(); clearTimeout(timer); signal?.removeEventListener('abort', abort);
  }
}
export async function apiBytes(path: string, body?: unknown, signal?: AbortSignal): Promise<{ bytes: ArrayBuffer; mediaType: string }> {
  const finish = beginRequest();
  const controller = new AbortController(); const abort = () => controller.abort();
  signal?.addEventListener('abort', abort, { once: true }); if (signal?.aborted) abort();
  const timer = setTimeout(abort, 30_000);
  try {
    const response = await authorizedFetch(path, { method: body === undefined ? 'GET' : 'POST',
      headers: body === undefined ? {} : { 'Content-Type': protobufType },
      body: body === undefined ? undefined : path === 'library/epub/resource' ? proto.EpubResourceRequest.encode(proto.EpubResourceRequest.fromObject(body as Record<string, unknown>)).finish().slice().buffer : (() => { throw new Error('不支持的资源请求'); })(), signal: controller.signal });
    if (!response.ok) { const value = await responseValue(response, path).catch(() => ({})); throw new ApiError(value?.error || `读取资源失败（${response.status}）`, response.status, value?.code); }
    return { bytes: await response.arrayBuffer(), mediaType: response.headers.get('X-Shenread-Media-Type') || response.headers.get('Content-Type') || 'application/octet-stream' };
  } catch (failure) {
    if (failure instanceof ApiError || signal?.aborted) throw failure;
    throw new ApiError('读取资源失败，请检查手机连接后重试。', 0);
  } finally { finish(); clearTimeout(timer); signal?.removeEventListener('abort', abort); }
}
export function asPage<T>(value: Page<T> | T[], page: number, pageSize: number): Page<T> {
  return Array.isArray(value) ? { items: value.slice(page * pageSize, (page + 1) * pageSize), total: value.length, page, pageSize } : value;
}
export function textOf(value: unknown): string { return typeof value === 'string' ? value : JSON.stringify(value, null, 2) || ''; }
export function messageOf(error: unknown) { return error instanceof Error ? error.message : '操作失败，请重试。'; }
export function downloadText(name: string, content: string) {
  const url = URL.createObjectURL(new Blob([content], { type: 'application/json' }));
  const link = document.createElement('a'); link.href = url; link.download = name; document.body.appendChild(link); link.click(); link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

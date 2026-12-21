import { appUpdate, isReadOnlyRequest, requiresCurrentClient } from './appUpdate'
import { recordLoginFailure, type LoginFailure } from './loginDiagnostics'

export interface ApiEnvelope<T> {
  requestId: string
  code: string
  message: string
  data: T
  fieldErrors: Array<{ field: string; message: string }>
  timestamp: string
}

export class ApiError extends Error {
  constructor(message: string, public readonly status: number, public readonly code: string, public readonly requestId: string, public readonly fieldErrors: ApiEnvelope<never>['fieldErrors'] = []) { super(message) }
}

const API_BASE = String(import.meta.env.VITE_API_BASE_URL || '/api/v1').replace(/\/$/, '')
let csrf: { headerName: string; token: string } | null = null
let loginPreparation: Promise<LoginFailure | undefined> | undefined
let csrfGeneration = 0
let expectedAccount = ''
let accountChanged = false
export function setRequestAccount(account: string) { expectedAccount = account.trim().toUpperCase(); accountChanged = false }
export function hasRequestAccountChanged() { return accountChanged }
function accountError() {
  accountChanged = true
  if (typeof window !== 'undefined') window.dispatchEvent(new CustomEvent('quotation:account-changed'))
  return new ApiError('登录账号已在其他页面切换，当前操作未提交。请保留所需内容，刷新后确认账号。', 409, 'ACCOUNT_CHANGED', 'account-guard')
}
function guardAccount(path: string, account: string) {
  if (!/^\/auth\/(login|csrf|me)(?:[/?]|$)/.test(path) && (accountChanged || account !== expectedAccount)) throw accountError()
}

async function parseEnvelope<T>(response: Response): Promise<ApiEnvelope<T>> {
  let body: ApiEnvelope<T>
  try { body = await response.json() as ApiEnvelope<T> }
  catch (error) {
    if (error instanceof Error && ['AbortError', 'TimeoutError'].includes(error.name)) throw error
    throw new ApiError('服务器返回了无法识别的响应', response.status, 'INVALID_RESPONSE', response.headers.get('X-Request-Id') || 'unknown')
  }
  if (!response.ok) {
    if (body.code === 'ACCOUNT_CHANGED') throw accountError()
    if (response.status === 401 && typeof window !== 'undefined') window.dispatchEvent(new CustomEvent('quotation:session-expired'))
    throw new ApiError(body.message || '请求失败', response.status, body.code || 'REQUEST_FAILED', body.requestId, body.fieldErrors || [])
  }
  return body
}

export type RequestPhase = 'preparing' | 'csrf' | 'version' | 'sending' | 'reading' | 'received'
export interface RequestTrace {
  id: string
  mark: (phase: RequestPhase, status?: number) => void
}

// A random correlation ID survives proxies that replace X-Request-Id.
function traceQuery(trace?: RequestTrace) {
  return trace ? '?previewTrace=' + encodeURIComponent(trace.id) : ''
}
async function ensureCsrf(signal?: AbortSignal | null, trace?: RequestTrace) {
  if (csrf) return csrf
  const generation = csrfGeneration
  trace?.mark('csrf')
  const response = await fetch(`${API_BASE}/auth/csrf${traceQuery(trace)}`, { credentials: 'include', cache: 'no-store', headers: { Accept: 'application/json' }, signal: signal || AbortSignal.timeout(20_000) })
  const token = (await parseEnvelope<{ headerName: string; token: string }>(response)).data
  signal?.throwIfAborted()
  if (generation !== csrfGeneration) throw new DOMException('Session changed', 'AbortError')
  if (typeof token?.headerName !== 'string' || !token.headerName || typeof token.token !== 'string' || !token.token) {
    throw new ApiError('登录校验信息无效', response.status, 'INVALID_RESPONSE', 'unknown')
  }
  csrf = token
  return token
}

// Only prepare the CSRF token. Never send credentials before an explicit submit.
export function prepareLoginCsrf(refresh = false): Promise<LoginFailure | undefined> {
  if (loginPreparation) return loginPreparation
  if (refresh) csrf = null
  if (csrf) return Promise.resolve(undefined)
  const started = Date.now()
  const pending = ensureCsrf(AbortSignal.timeout(4000))
    .then(() => undefined, error => recordLoginFailure('prepare', error, started))
    .finally(() => { if (loginPreparation === pending) loginPreparation = undefined })
  loginPreparation = pending
  return pending
}

export async function request<T>(path: string, init: RequestInit = {}, trace?: RequestTrace): Promise<T> {
  const account = expectedAccount
  guardAccount(path, account)
  const method = String(init.method || 'GET').toUpperCase()
  const isLogin = path === '/auth/login' && method === 'POST'
  let loginStarted = 0
  const needsCurrentClient = requiresCurrentClient(path, method)
  // Bound every network stage that can hold quotation initialization/submission open.
  // Import/export requests have separate, deliberately longer deadlines.
  const batchMutation = method === 'POST' && /^\/batch-single-quotations(?:\/[^/]+\/(?:corrections|review))?$/.test(path)
  const purchaseMutation = (method === 'PUT' && path === '/purchase-products/batch')
    || (method === 'POST' && /^\/purchase-products\/[^/]+\/(?:maintenance|promote)$/.test(path))
  const bounded = purchaseMutation || batchMutation || /^\/(quotation-readiness|quotation-drafts\/mine\/state)(?:[?]|$)/.test(path)
    || (method === 'POST' && /^\/quotations(?:\/[^/]+\/resubmit)?$/.test(path))
    || /^\/quotations\/[^/]+\/fob-corrections(?:\/|$)/.test(path)
    || path === '/quotations/fob/preview'
  const deadline = bounded ? new AbortController() : undefined
  const timer = deadline ? setTimeout(() => deadline.abort(new DOMException('Quotation request timed out', 'TimeoutError')), batchMutation ? 120_000 : 30_000) : undefined
  const signal = deadline ? (init.signal ? AbortSignal.any([init.signal, deadline.signal]) : deadline.signal) : init.signal
  const headers = new Headers(init.headers)
  headers.set('Accept', 'application/json')
  headers.set('X-Request-Id', trace?.id ?? crypto.randomUUID())
  if (account) headers.set('X-Expected-Account', account)
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json')
  const endOperation = !isReadOnlyRequest(path, method) ? appUpdate.beginOperation() : () => undefined
  try {
    if (needsCurrentClient) appUpdate.assertCurrent()
    if (!['GET', 'HEAD', 'OPTIONS'].includes(method)) {
      if (isLogin) {
        const generation = csrfGeneration
        let failure = await prepareLoginCsrf()
        // Only the credential-free GET may be retried, once, on a transient failure.
        if (failure && generation === csrfGeneration && ['network', 'timeout'].includes(failure.reason)) {
          failure = await prepareLoginCsrf()
        }
        if (failure) throw failure
        if (generation !== csrfGeneration) throw new DOMException('Session changed', 'AbortError')
      }
      const token = await ensureCsrf(signal, trace)
      headers.set(token.headerName, token.token)
    }
    guardAccount(path, account)
    if (needsCurrentClient) {
      trace?.mark('version')
      await appUpdate.ensureCurrent(signal)
    }
    guardAccount(path, account)
    signal?.throwIfAborted()
    if (isLogin) loginStarted = Date.now()
    trace?.mark('sending')
    const response = await fetch(`${API_BASE}${path}${traceQuery(trace)}`, { ...init, signal: signal ?? (isLogin ? AbortSignal.timeout(15_000) : undefined), method, headers, credentials: 'include' })
    trace?.mark('reading', response.status)
    const result = await parseEnvelope<T>(response)
    trace?.mark('received')
    if (isLogin && !result?.data) throw new ApiError('登录信息无效', response.status, 'INVALID_RESPONSE', 'unknown')
    guardAccount(path, account)
    return result.data
  } catch (error) {
    if (loginStarted && !(error instanceof ApiError && error.status === 401 && error.code !== 'INVALID_RESPONSE')) {
      if (csrf && error instanceof ApiError && error.status === 403) resetCsrf()
      throw recordLoginFailure('submit', error, loginStarted)
    }
    if (deadline?.signal.aborted && !init.signal?.aborted) {
      const message = purchaseMutation ? '请求超时，保存结果尚未确认，当前输入已保留。请先重新查询采购资料，核对后再重试。'
        : method === 'GET' ? '报价资料读取超时，请检查网络后重试，当前输入已保留。'
        : '请求超时，保存结果尚未确认，当前输入已保留。请先查看报价记录；如需重试，请保持内容不变，勿刷新页面。'
      throw new ApiError(message, 0, purchaseMutation ? 'PURCHASE_REQUEST_TIMEOUT' : 'QUOTATION_REQUEST_TIMEOUT', headers.get('X-Request-Id') || 'unknown')
    }
    throw error
  } finally {
    endOperation()
    if (timer !== undefined) clearTimeout(timer)
  }
}

export interface UploadProgress { loaded:number;total:number;percent:number;bytesPerSecond:number;phase?:'hashing'|'uploading'|'confirming' }
export function uploadForm<T>(path:string,form:FormData,onProgress?:(progress:UploadProgress)=>void,extraHeaders:HeadersInit={}){
  const account=expectedAccount
  const xhr=new XMLHttpRequest();const controller=new AbortController();let startedAt=performance.now()
  const endOperation=appUpdate.beginOperation()
  const promise=(async()=>{guardAccount(path,account);const needsCurrentClient=requiresCurrentClient(path,'POST');if(needsCurrentClient)appUpdate.assertCurrent();const token=await ensureCsrf(AbortSignal.any([controller.signal,AbortSignal.timeout(20_000)]));if(needsCurrentClient)await appUpdate.ensureCurrent(controller.signal);guardAccount(path,account);controller.signal.throwIfAborted();return await new Promise<T>((resolve,reject)=>{
    xhr.open('POST',`${API_BASE}${path}`);xhr.withCredentials=true;const headers=new Headers(extraHeaders);headers.set('Accept','application/json');headers.set('X-Request-Id',crypto.randomUUID());headers.set(token.headerName,token.token);if(account)headers.set('X-Expected-Account',account);headers.forEach((value,name)=>xhr.setRequestHeader(name,value));startedAt=performance.now()
    xhr.upload.onprogress=event=>{const elapsed=Math.max((performance.now()-startedAt)/1000,0.001);const total=event.lengthComputable?event.total:0;onProgress?.({loaded:event.loaded,total,percent:total?Math.min(100,Math.round(event.loaded*100/total)):0,bytesPerSecond:event.loaded/elapsed})}
    xhr.onerror=()=>reject(new ApiError('网络连接中断，文件未上传完成',xhr.status||0,'UPLOAD_NETWORK_ERROR',xhr.getResponseHeader('X-Request-Id')||'unknown'))
    xhr.onabort=()=>reject(new DOMException('上传已取消','AbortError'))
    xhr.onload=()=>{let body:ApiEnvelope<T>;try{body=JSON.parse(xhr.responseText) as ApiEnvelope<T>}catch{reject(new ApiError('服务器返回了无法识别的响应',xhr.status,'INVALID_RESPONSE',xhr.getResponseHeader('X-Request-Id')||'unknown'));return}if(body.code==='ACCOUNT_CHANGED'){reject(accountError());return}try{guardAccount(path,account)}catch(error){reject(error);return}if(xhr.status<200||xhr.status>=300){if(xhr.status===401&&typeof window!=='undefined')window.dispatchEvent(new CustomEvent('quotation:session-expired'));reject(new ApiError(body.message||'请求失败',xhr.status,body.code||'REQUEST_FAILED',body.requestId,body.fieldErrors||[]));return}resolve(body.data)}
    xhr.send(form)
  })})().finally(endOperation)
  return {promise,cancel:()=>{controller.abort(new DOMException('上传已取消','AbortError'));xhr.abort()}}
}

export type ConditionalGetResult<T> = { status: 200; data: T; etag: string } | { status: 304; data: null; etag: string }

export async function conditionalGet<T>(path: string, options: { etag?: string; signal?: AbortSignal } = {}): Promise<ConditionalGetResult<T>> {
  const account = expectedAccount
  guardAccount(path, account)
  const headers = new Headers({ Accept: 'application/json', 'X-Request-Id': crypto.randomUUID() })
  if (account) headers.set('X-Expected-Account', account)
  if (options.etag) headers.set('If-None-Match', options.etag)
  const deadline = new AbortController()
  const timer = setTimeout(() => deadline.abort(new DOMException('Logistics read timed out', 'TimeoutError')), 30_000)
  const signal = options.signal ? AbortSignal.any([options.signal, deadline.signal]) : deadline.signal
  try {
    const response = await fetch(`${API_BASE}${path}`, { method: 'GET', headers, credentials: 'include', signal })
    guardAccount(path, account)
    if (response.status === 304) return { status: 304, data: null, etag: response.headers.get('ETag') || options.etag || '' }
    const result = await parseEnvelope<T>(response)
    guardAccount(path, account)
    return { status: 200, data: result.data, etag: response.headers.get('ETag') || '' }
  } catch (error) {
    if (deadline.signal.aborted && !options.signal?.aborted) {
      throw new ApiError('物流资料读取超时，请重新加载，当前输入已保留', 0, 'LOGISTICS_READ_TIMEOUT', headers.get('X-Request-Id') || 'unknown')
    }
    throw error
  } finally { clearTimeout(timer) }
}

export const api = {
  get: <T>(path: string, init?: RequestInit) => request<T>(path, init),
  post: <T>(path: string, body?: unknown, idempotencyKey?: string) => request<T>(path, { method: 'POST', body: body instanceof FormData ? body : body === undefined ? undefined : JSON.stringify(body), headers: idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : undefined }),
  put: <T>(path: string, body?: unknown, headers?: HeadersInit) => request<T>(path, { method: 'PUT', body: body instanceof FormData ? body : JSON.stringify(body), headers }),
  patch: <T>(path: string, body: unknown, headers?: HeadersInit) => request<T>(path, { method: 'PATCH', body: JSON.stringify(body), headers }),
  delete: <T>(path: string, headers?: HeadersInit) => request<T>(path, { method: 'DELETE', headers }),
}

export function idempotencyKey(prefix = 'web') { return `${prefix}:${crypto.randomUUID()}` }
export function resetCsrf() { csrfGeneration++; csrf = null; loginPreparation = undefined }

export interface PreparedDownload { url: string; filename: string }

/** Prepare an authenticated native HTTP download instead of an unsupported Blob URL. */
export async function downloadFile(parameters: URLSearchParams): Promise<PreparedDownload> {
  const result = await api.get<PreparedDownload>(`/logistics/rebuild/downloads/prepare?${parameters}`)
  if (!result.url.startsWith('/api/v1/logistics/rebuild/') || result.url.includes('\\') || !result.filename) throw new Error('服务器返回的下载地址不合法')
  return result
}

// Background diagnostics deliberately have no access to paste rows or business requests.
export const phases = ['preparing', 'csrf', 'version', 'sending', 'reading', 'received'] as const
type Phase = typeof phases[number]
export interface PasteReport {
  traceId: string
  result: 'failed' | 'timeout' | 'slow' | 'cancelled'
  mode: 'standard' | 'shared'
  online: boolean
  startedAt: number
  elapsed: number
  phase: Phase
  status: number
  times: Partial<Record<Phase, number>>
}
type Owner = { id: string; account: string }
const root = 'quotation.paste.outbox.v1.'
const api = String(import.meta.env.VITE_API_BASE_URL || '/api/v1').replace(/\/$/, '')
const day = 86_400_000
const limit = 20
const memory = new Map<string, PasteReport>()
let owner: Owner | undefined
let timer: ReturnType<typeof setTimeout> | undefined
let sending = false
let failures = 0

// Rebuild from an allowlist even when reading a cached entry. Never forward arbitrary JSON.
function clean(input: PasteReport): PasteReport | undefined {
  const { traceId, result, mode, online, startedAt, elapsed, phase, status } = input
  if (typeof traceId !== 'string' || !/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/.test(traceId)
    || !['failed', 'timeout', 'slow', 'cancelled'].includes(result) || !['standard', 'shared'].includes(mode)
    || !phases.includes(phase) || typeof online !== 'boolean'
    || !Number.isSafeInteger(startedAt) || Math.abs(Date.now() - startedAt) > day
    || !Number.isInteger(elapsed) || elapsed < 0 || elapsed > day
    || !Number.isInteger(status) || (status !== 0 && (status < 100 || status > 599))) return
  const times: PasteReport['times'] = {}
  let last = 0
  for (const step of phases) {
    const ms = input.times?.[step]
    if (ms === undefined) continue
    if (!Number.isInteger(ms) || ms < last || ms > elapsed) return
    last = ms
    times[step] = ms
  }
  if (Object.keys(times).at(-1) !== phase) return
  return { traceId, result, mode, online, startedAt, elapsed, phase, status, times }
}

function remove(key: string) {
  memory.delete(key)
  try { localStorage.removeItem(key) } catch { /* storage disabled */ }
}

function queue(id: string) {
  const prefix = root + id + '.'
  const entries = new Map(memory)
  try {
    for (const key of Object.keys(localStorage)) {
      if (!key.startsWith(root)) continue
      try {
        const raw = localStorage.getItem(key)
        const report = raw && raw.length <= 1024 ? clean(JSON.parse(raw)) : undefined
        if (!report || !key.endsWith('.' + report.traceId)) remove(key)
        else if (key === prefix + report.traceId) entries.set(key, report)
      } catch { remove(key) }
    }
  } catch { /* memory-only fallback */ }
  const sorted = [...entries].filter(([key, report]) => {
    if (!clean(report)) { remove(key); return false }
    return key.startsWith(prefix)
  }).sort((a, b) => a[1].startedAt - b[1].startedAt)
  while (sorted.length > limit) remove(sorted.shift()![0])
  return sorted
}

function schedule(delay: number) {
  clearTimeout(timer)
  if (owner && !sending) timer = setTimeout(() => { void flush() }, delay)
}

async function flush() {
  const session = owner
  if (!session || sending || navigator.onLine === false) return
  const entry = queue(session.id)[0]
  if (!entry) return
  const [key, report] = entry
  sending = true
  const controller = new AbortController()
  const end = setTimeout(() => controller.abort(), 6000)
  try {
    // An expired background request must never log out a busy page or change its CSRF cache.
    const init = { credentials: 'same-origin', cache: 'no-store', signal: controller.signal } as const
    const token = await fetch(api + '/auth/csrf', init)
    if (!token.ok) throw new Error()
    const csrf = (await token.json()).data
    if (owner !== session || csrf?.headerName !== 'X-XSRF-TOKEN' || !csrf.token) throw new Error()
    const response = await fetch(api + '/diagnostics/purchase-paste', {
      ...init, method: 'POST', body: JSON.stringify(report),
      headers: { 'Content-Type': 'application/json', 'X-Expected-Account': session.account, 'X-XSRF-TOKEN': csrf.token },
    })
    if (response.status !== 422 && (!response.ok || (await response.json()).data !== report.traceId)) throw new Error()
    remove(key)
    failures = 0
  } catch {
    failures = Math.min(failures + 1, 6)
  } finally {
    clearTimeout(end)
    sending = false
    if (owner) schedule(owner !== session || !failures ? 1000 : Math.min(300_000, 5000 * 2 ** failures))
  }
}

function online() { failures = 0; schedule(100) }
export function setPasteReportOwner(next?: Owner) {
  window.removeEventListener('online', online)
  owner = next
  failures = 0
  if (owner) window.addEventListener('online', online)
  schedule(250)
}

export function capturePasteReporter() {
  const session = owner
  return (input: PasteReport) => {
    if (!session || (input.result === 'cancelled' && input.elapsed < 5000)) return
    const report = clean(input)
    if (!report) return
    const key = root + session.id + '.' + report.traceId
    try { localStorage.setItem(key, JSON.stringify(report)) } catch { memory.set(key, report) }
    queue(session.id)
    if (owner?.id === session.id && !failures) schedule(0)
  }
}

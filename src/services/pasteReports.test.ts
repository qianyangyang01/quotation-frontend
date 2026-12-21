// @vitest-environment happy-dom
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { capturePasteReporter, setPasteReportOwner, type PasteReport } from './pasteReports'
import { startPasteCheck } from './pasteDiagnostics'

const user = { id: 'purchase-a', account: 'A' }
const issue = (): PasteReport => ({
  traceId: crypto.randomUUID(), result: 'timeout', mode: 'shared', online: false, startedAt: Date.now(),
  elapsed: 15000, phase: 'sending', status: 0, times: { preparing: 0, sending: 100 },
})
const token = () => Response.json({ data: { headerName: 'X-XSRF-TOKEN', token: 'test-only' } })
const send = vi.fn()
beforeEach(() => {
  vi.useFakeTimers()
  localStorage.clear()
  vi.stubGlobal('fetch', send)
  setPasteReportOwner(user)
})
afterEach(() => {
  setPasteReportOwner()
  send.mockReset()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  vi.useRealTimers()
  localStorage.clear()
})

it('replays only with the originating account and strips nontechnical cached fields', async () => {
  const input = issue()
  capturePasteReporter()(input)
  const key = localStorage.key(0)!
  localStorage.setItem(key, JSON.stringify({ ...input, sku: 'PRIVATE', times: { ...input.times, notes: 'PRIVATE' } }))
  setPasteReportOwner({ id: 'purchase-b', account: 'B' })
  await vi.advanceTimersByTimeAsync(500)
  expect(send).not.toHaveBeenCalled()
  send.mockResolvedValueOnce(token()).mockResolvedValueOnce(Response.json({ data: input.traceId }))
  setPasteReportOwner(user)
  await vi.advanceTimersByTimeAsync(500)
  expect(send).toHaveBeenCalledTimes(2)
  expect(send.mock.calls[1]![0]).toBe('/api/v1/diagnostics/purchase-paste')
  expect(send.mock.calls[1]![1].headers['X-Expected-Account']).toBe('A')
  expect(JSON.parse(send.mock.calls[1]![1].body)).toEqual(input)
  expect(localStorage.getItem(key)).toBeNull()
})

it('retries only the report after network recovery and records technical timings', async () => {
  const attempt = startPasteCheck(true)
  attempt.trace.mark('sending')
  send.mockRejectedValueOnce(new TypeError('disconnected'))
  attempt.record('超时')
  await vi.advanceTimersByTimeAsync(200)
  expect(send).toHaveBeenCalledTimes(1)
  expect(localStorage.length).toBe(1)
  send.mockResolvedValueOnce(token()).mockResolvedValueOnce(Response.json({ data: attempt.trace.id }))
  window.dispatchEvent(new Event('online'))
  await vi.advanceTimersByTimeAsync(500)
  const body = JSON.parse(send.mock.calls[2]![1].body)
  expect(body).toMatchObject({ mode: 'shared', result: 'timeout', phase: 'sending', traceId: attempt.trace.id })
  expect(send.mock.calls.some(([url]) => url.includes('/confirm') || url.includes('/preview'))).toBe(false)
  expect(localStorage.length).toBe(0)
})

it('bounds the queue, expires stale entries, skips normal cancellation and never sends after logout', async () => {
  startPasteCheck().record('取消')
  expect(localStorage.length).toBe(0)
  const capture = capturePasteReporter()
  for (let n = 0; n < 25; n++) capture(issue())
  expect(localStorage.length).toBe(20)
  setPasteReportOwner()
  await vi.advanceTimersByTimeAsync(86400001)
  setPasteReportOwner(user)
  await vi.advanceTimersByTimeAsync(500)
  expect(localStorage.length).toBe(0)
  expect(send).not.toHaveBeenCalled()
})

it('does not send when the session changes during token preparation', async () => {
  let resolve!: (r: Response) => void
  send.mockImplementationOnce(() => new Promise(r => { resolve = r }))
  capturePasteReporter()(issue())
  await vi.advanceTimersByTimeAsync(10)
  setPasteReportOwner({ id: 'purchase-b', account: 'B' })
  resolve(token())
  await vi.advanceTimersByTimeAsync(1000)
  expect(send).toHaveBeenCalledTimes(1)
  expect(localStorage.length).toBe(1)
})

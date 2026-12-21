import type { RequestTrace, RequestPhase } from './http'

const labels: Record<RequestPhase, string> = {
  preparing: '准备校验', csrf: '获取登录校验信息', version: '检查页面版本',
  sending: '等待预览响应', reading: '读取预览内容', received: '生成预览页面',
}
const storageKey = 'quotation.purchase.lastPreviewIssue.v1'
export function lastPasteIssue() {
  try { return sessionStorage.getItem(storageKey)?.slice(0, 700) || '' } catch { return '' }
}

export function startPasteCheck() {
  const controller = new AbortController()
  const startedAt = Date.now()
  const start = performance.now()
  const id = crypto.randomUUID()
  let phase: RequestPhase = 'preparing'
  const events: string[] = []
  const trace: RequestTrace = {
    id,
    mark(next, status) {
      if (controller.signal.aborted) return
      phase = next
      events.push(labels[next] + ' ' + Math.round(performance.now() - start) + 'ms' + (status ? ' HTTP ' + status : ''))
    },
  }
  // Only timing and technical identifiers. No cell values, response text or session tokens.
  function record(result: '取消' | '超时' | '失败' | '较慢') {
    const line = [new Date(startedAt).toISOString(), id, result + ' ' + Math.round(performance.now() - start) + 'ms', ...events].join(' · ')
    try { sessionStorage.setItem(storageKey, line) } catch { /* storage may be disabled */ }
    return line
  }
  return { controller, trace, record, stage: () => labels[phase], elapsed: () => performance.now() - start }
}


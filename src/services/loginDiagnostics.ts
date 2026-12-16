import { shallowRef } from 'vue'

const stages = { session: '检查会话', prepare: '连接登录服务', submit: '提交登录', verify: '核对登录结果', page: '打开工作区' }
const reasons = {
  offline: '浏览器离线', network: '连接中断', timeout: '等待超时', invalid: '响应异常',
  busy: '服务繁忙', limited: '请求过于频繁', denied: '请求被拒绝', server: '服务异常',
}
type Stage = keyof typeof stages
type Reason = keyof typeof reasons
interface Incident { time: number; stage: Stage; reason: Reason; status: number; ms: number; online: boolean }
const key = 'quotation.login.diagnostics.v1'
const retention = 7 * 86400000

// Rebuild only whitelisted fields, including when reading a previously modified browser store.
function readIncidents(): Incident[] {
  try {
    const raw = localStorage.getItem(key)
    if (!raw) return []
    const data = JSON.parse(raw)
    if (!Array.isArray(data)) return []
    const now = Date.now()
    const valid = data.slice(0, 20).flatMap(item => {
      if (!item || typeof item !== 'object') return []
      const { time, stage, reason, status, ms, online } = item
      if (!Number.isSafeInteger(time) || time > now || now - time > retention ||
          typeof stage !== 'string' || !Object.keys(stages).includes(stage) ||
          typeof reason !== 'string' || !Object.keys(reasons).includes(reason) ||
          !Number.isInteger(status) || status < 0 || status > 599 ||
          !Number.isSafeInteger(ms) || ms < 0 || typeof online !== 'boolean') return []
      return [{ time, stage: stage as Stage, reason: reason as Reason, status, ms, online }]
    })
    if (!valid.length) localStorage.removeItem(key)
    else if (JSON.stringify(valid) !== raw) localStorage.setItem(key, JSON.stringify(valid))
    return valid
  } catch { return [] }
}

export const loginIncidents = shallowRef(readIncidents())
function save(items: Incident[]) {
  loginIncidents.value = items
  try {
    if (items.length) localStorage.setItem(key, JSON.stringify(items))
    else localStorage.removeItem(key)
  } catch { /* Private browsing can disable storage. Keep this tab usable. */ }
}
export function clearLoginIncidents() { save([]) }
export function describeIncident(item: Incident) {
  const time = new Date(item.time).toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' })
  const status = item.status ? 'HTTP ' + item.status : '无响应码'
  const reason = item.stage === 'verify' && item.status === 401 ? '未找到已登录会话' : reasons[item.reason]
  const network = item.reason === 'offline' ? [] : [item.online ? '浏览器在线' : '浏览器离线']
  return [time, stages[item.stage], reason, status, item.ms + ' 毫秒', ...network].join(' · ')
}

export class LoginFailure extends Error {
  constructor(public readonly stage: Stage, public readonly reason: Reason, public readonly status: number, public readonly code?: string) {
    super(reason === 'limited' ? '登录请求过于频繁，请稍后再试。'
      : reason === 'busy' ? '登录服务繁忙，请稍后再试。'
      : reason === 'denied' ? '登录请求被拒绝，请重新检测连接后再试。'
      : stage === 'submit' ? '未能确认登录结果，请检查连接后再试。'
      : '暂时无法连接登录服务，请检查网络后重试。')
  }
  get uncertain() {
    return this.stage === 'submit' && !['limited', 'denied', 'busy'].includes(this.reason)
  }
}

export function recordLoginFailure(stage: Stage, error: unknown, started: number) {
  const online = globalThis.navigator?.onLine !== false
  const status = error && typeof error === 'object' && 'status' in error && typeof error.status === 'number' ? error.status : 0
  const code = error && typeof error === 'object' && 'code' in error && typeof error.code === 'string' ? error.code : undefined
  const reason = status === 429 ? 'limited' : status === 503 ? 'busy' : status >= 500 ? 'server'
    : status >= 400 ? 'denied' : code === 'INVALID_RESPONSE' ? 'invalid' : !online ? 'offline'
    : error instanceof Error && ['TimeoutError', 'AbortError'].includes(error.name) ? 'timeout' : 'network'
  const time = Date.now()
  const item = { time, stage, reason, status, ms: Math.max(0, time - started), online } satisfies Incident
  save([item, ...loginIncidents.value.filter(entry => time - entry.time < retention)].slice(0, 20))
  return new LoginFailure(stage, reason, status, code)
}

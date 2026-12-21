import { exportModel, type BatchExportRow, type ExportPrice } from './logisticsBatchExport'

type Change = { label: string; before: string; after: string }
export type DetailKind = 'changed' | 'same' | 'review'
export interface BatchDetail { row: BatchExportRow; kind: DetailKind; changes: Change[]; status: string }

const grams = (value = 0) => `${Math.round(value * 1e6) / 1000}g`
export const band = (r: ExportPrice) => `${r.weightFromInclusive ? '[' : '('}${grams(r.weightFromKg)}, ${grams(r.weightToKg)}${r.weightToInclusive === false ? ')' : ']'}`
const money = (r: ExportPrice, v?: number) => v == null ? '未记录' : v === 0 ? '0' : (r.currency && r.currency !== 'CNY' ? r.currency + ' ' : '¥') + v
const yes = (v?: boolean) => v ? '是' : '否'
function fields(r: ExportPrice) {
  const result: Record<string, string> = {
    '起重': r.minChargeWeightKg ? grams(r.minChargeWeightKg) : '未设置',
    '起计重量': grams(r.startWeightKg), '计费方式': exportModel(r),
    '公斤价': money(r, r.pricePerKg), '每票费': money(r, r.registrationFee ?? 0),
    '区间价': money(r, r.intervalPrice ?? 0), '进位': grams(r.billingStepKg),
    '分段进位': r.billingStepBands?.map(s => `超过 ${grams(s.aboveKg)} 按 ${grams(s.stepKg)}`).join('、') || '无',
    '首重': grams(r.firstWeightKg), '首重价': money(r, r.firstWeightPrice ?? 0),
    '续重': grams(r.nextWeightKg), '续重价': money(r, r.nextWeightPrice ?? 0),
    '附加费': money(r, r.surcharge ?? 0), '燃油比例': String(r.fuelSurchargeRate || 0),
    '允许属性': r.allowedMarks || '未设置', '禁运属性': r.prohibitedMarks || '未设置',
    '分区排除': yes(r.zoneExclude), '禁运普货': yes(r.prohibitGeneralCargo), '计体积重': yes(r.volumetric),
    '体积系数': String(r.volumeDivisor || 0), '周长上限': (r.maxPerimeterCm || 0) + 'cm',
    '单边上限': (r.maxSideCm || 0) + 'cm', '可报价': yes(r.quoteReady !== false),
    '待处理': r.blockingReason || r.pendingReason || '无',
  }
  return result
}
function single(r?: ExportPrice) {
  if (!r) return '—'
  const f = fields(r)
  const keys = [r.pricingModel === 'per-piece-500g' ? '区间价' : '公斤价', '每票费']
  if (r.firstWeightPrice || r.nextWeightPrice) keys.push('首重','首重价','续重','续重价')
  if (r.minChargeWeightKg) keys.push('起重')
  return keys.map(k => k + ' ' + f[k]).join(' · ')
}

// A boundary extension can appear as both an added sliver and an overlapping
// segment in the aligned export. Show it once when both source tiers have a
// unique counterpart. Keep splits, mergers and ambiguous matches separate.
export function batchDetails(rows: BatchExportRow[]): BatchDetail[] {
  const routes = new Map<string, BatchExportRow[]>()
  for (const row of rows) {
    const key = JSON.stringify([row.version.id, row.country, row.region, row.origin])
    const route = routes.get(key) ?? []
    route.push(row)
    routes.set(key, route)
  }
  return [...routes.values()].flatMap(routeDetails)
}

function routeDetails(rows: BatchExportRow[]): BatchDetail[] {
  const pairs = new Map<ExportPrice, Set<ExportPrice>>()
  function pair(a: ExportPrice, b: ExportPrice) {
    const set = pairs.get(a) ?? new Set()
    set.add(b)
    pairs.set(a, set)
  }
  for (const { before, after } of rows) {
    if (before && after) { pair(before, after); pair(after, before) }
  }
  function unique(r?: ExportPrice) {
    const matches = r && pairs.get(r)
    return matches?.size === 1 && pairs.get(matches.values().next().value!)?.size === 1
  }
  const details: BatchDetail[] = []
  for (const row of rows) {
    const { before, after, status } = row
    if (!before || !after) {
      if ((status === '新增' || status === '移除') && unique(before || after)) continue
      const review = !['新增','移除','首次记录'].includes(status)
      details.push({ row, kind: review ? 'review' : 'changed', status, changes: [
        { label: status, before: single(before), after: single(after) },
      ] })
      continue
    }
    const a = fields(before), b = fields(after)
    if ((before.currency || 'CNY') !== (after.currency || 'CNY')) {
      a['币种'] = before.currency || 'CNY'
      b['币种'] = after.currency || 'CNY'
    }
    const changes = Object.keys(a).filter(k => a[k] !== b[k]).map(label => ({ label, before: a[label]!, after: b[label]! }))
    if (band(before) !== band(after)) changes.unshift({ label: '重量区间', before: band(before), after: band(after) })
    const kind = changes.length ? 'changed' : row.category === 'same' ? 'same' : 'review'
    if (!changes.length) changes.push({ label: status, before: single(before), after: single(after) })
    details.push({ row, kind, changes, status: kind === 'changed' && status === '不变' ? '区间调整' : status })
  }
  return details
}

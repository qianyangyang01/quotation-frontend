import type { BatchResult, Price, Version } from './logisticsRebuild'

export type RateCheck = Pick<Price, 'rowKey' | 'sourceSheet' | 'sourceRow' | 'sourceOriginalRate' | 'sourceOriginalRateCell' | 'sourceRateWarning' | 'sourceSettlementRateCell'>
export type RateNotice = { channel: string; row: Price; before?: string; warning?: string }

function original(rate?: string) {
  const n = Number(rate)
  return n > 0 && Number.isFinite(n) ? n : undefined
}

function notice(channel: string, row: Price, previous?: Price): RateNotice[] {
  const before = original(previous?.sourceOriginalRate)
  const after = original(row.sourceOriginalRate)
  const changed = before && after && before !== after && row.pricePerKg != null
    && previous?.pricePerKg === row.pricePerKg
    && row.weightFromKg === previous.weightFromKg && row.weightToKg === previous.weightToKg
    && row.weightFromInclusive === previous.weightFromInclusive && row.weightToInclusive === previous.weightToInclusive
  if (!changed && !row.sourceRateWarning) return []
  return [{ channel, row, before: changed ? String(before) : undefined, warning: row.sourceRateWarning }]
}

export function versionRateNotices(version: Version, channel = '') {
  const notices: RateNotice[] = []
  const seen = new Set<string>()
  for (const diff of version.diffRows || []) {
    if (diff.type === 'removed') continue
    notices.push(...notice(channel, diff.row, diff.previous))
    if (diff.row.rowKey) seen.add(diff.row.rowKey)
  }
  for (const row of version.rows || []) {
    if (row.sourceRateWarning && (!row.rowKey || !seen.has(row.rowKey))) notices.push(...notice(channel, row))
  }
  return notices
}

// The worker returns the current version ID for a source-only change. Its historical
// diffs describe a different import, so compare this file with the matched live rows.
export function batchRateNotices(result: BatchResult, version: Version, checks: RateCheck[]) {
  if (version.id !== result.versionId || version.channelId !== result.channelId) throw new Error('渠道版本已变化')
  if (result.status !== 'unchanged' && result.basePublishedVersionId !== result.versionId)
    return versionRateNotices(version, result.channelName)
  const prior = new Map(version.rows?.map(row => [row.rowKey, row]))
  return checks.flatMap(check => {
    const prev = check.rowKey && prior.get(check.rowKey)
    if (!prev) throw new Error('档位无法匹配')
    return notice(result.channelName, { ...prev, ...check, sourceRateWarning: check.sourceRateWarning }, prev)
  })
}

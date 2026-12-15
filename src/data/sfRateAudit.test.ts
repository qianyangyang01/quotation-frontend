import { describe, it, expect } from 'vitest'
import { batchRateNotices, versionRateNotices } from './sfRateAudit'
import type { Version, Price, BatchResult } from './logisticsRebuild'

const row: Price = { areaName: '加拿大', countryCode: 'CA', rowKey: 'ca', weightFromKg: .151, weightToKg: 2, sourceOriginalRate: '99', pricePerKg: 64.35 }
const previous = { ...row, sourceOriginalRate: '108.0' }
const version = { id: 'v', channelId: 'cd', rows: [row], diffRows: [{ row, previous, key: 'ca', type: 'unchanged', changes: [] }] } as unknown as Version
const result: BatchResult = { channelName: 'CD', providerName: '顺丰', channelId: 'cd', versionId: 'v', status: 'draft' }

describe('顺丰原表核对', () => {
  it('shows list-only changes even on otherwise unchanged Canadian tiers', () => {
    expect(batchRateNotices(result, version, [])[0]).toMatchObject({ before: '108', row: { pricePerKg: 64.35 } })
    expect(versionRateNotices(version)).toHaveLength(1)
    expect(version.diffRows?.[0].changes).toHaveLength(0)
  })
  it('ignores removed rows, changed weight bands, different prices and equal numeric values', () => {
    for (const change of [{ pricePerKg: 64 }, { weightToKg: 3 }, { sourceOriginalRate: '99.0' }, { sourceOriginalRate: '' }]) {
      expect(versionRateNotices({ ...version, diffRows: [{ ...version.diffRows![0], previous: { ...previous, ...change } }] })).toHaveLength(0)
    }
    expect(versionRateNotices({ ...version, diffRows: [{ ...version.diffRows![0], type: 'removed' }] })).toHaveLength(0)
  })
  it('uses this upload for a reused version and cannot replay stale changes', () => {
    const reused = { ...result, status: 'unchanged' }
    expect(batchRateNotices(reused, version, [row])).toEqual([])
    const checks = [{ rowKey: 'ca', sourceOriginalRate: '102', sourceRateWarning: '折扣异常', sourceSettlementRateCell: 'I18' }]
    expect(batchRateNotices(reused, version, checks)[0]).toMatchObject({ before: '99', warning: '折扣异常', row: { sourceSettlementRateCell: 'I18' } })
    expect(() => batchRateNotices(reused, version, [{ rowKey: 'missing' }])).toThrow()
    expect(() => batchRateNotices(reused, { ...version, channelId: 'other' }, checks)).toThrow()
  })
  it('keeps warnings on newly added rows and versions without differences', () => {
    expect(versionRateNotices({ ...version, diffRows: [], rows: [{ ...row, sourceRateWarning: '请核对' }] })[0].warning).toBe('请核对')
  })
})

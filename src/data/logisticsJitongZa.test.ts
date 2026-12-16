import { readFileSync } from 'node:fs'
import { expect, it } from 'vitest'
import { calculateLogisticsFee, isPriceRowEligible, type LogisticsRule, type LogisticsPriceRow } from './logistics'
import { normalizeLogisticsPriceRow } from './logisticsRepository'
import { calculateFinanceQuoteTax, normalizeFinanceTaxSettings } from './financeTaxSettings'
import { financeAuthorizedChannelKeys, type FinanceChannelPolicy } from './financeChannelPolicies'

const root = process.env.JITONG_ZA_PACKAGE
const read = (name: string) => JSON.parse(readFileSync(`${root}/${name}.json`, 'utf8'))
const marks = ['化妆品', '带电', '保健品', '普货', '纯电', '香水', '服装', '非液体化妆品']
it.skipIf(!root)('checks every gram, finance permissions and DDP tax for the two ZA products', () => {
  const parsed = read('za-parsed').channels as {channelName: string; rows: LogisticsPriceRow[]}[]
  const published = process.env.JITONG_ZA_LIVE ? read('published-rules') as LogisticsRule[] : undefined
  const finance = published ? read('finance-after') : null
  expect(parsed).toHaveLength(2)
  if (published) expect(published).toHaveLength(2)
  for (const channel of parsed) {
    const special = channel.channelName.endsWith('特货')
    const attributes = special ? ['化妆品', '带电'] : ['保健品']
    const live = published?.find(r => r.relations.some(x => x.carrier === '极通环球' && x.channel === channel.channelName))
    if (published) expect(live).toBeDefined()
    const prices = (live?.prices ?? channel.rows).map(r => normalizeLogisticsPriceRow(r))
    expect(prices).toHaveLength(6)
    const rule = { id: 999, status: '启用', billingVerified: true, ...live, prices } as LogisticsRule
    for (const mark of marks) {
      const allowed = attributes.includes(mark)
      // Verified prices use the finance policy for authorization. Validate source restrictions separately.
      if (!live) expect(prices.every(row => isPriceRowEligible(row, [mark]))).toBe(allowed)
      if (allowed) expect(calculateLogisticsFee(rule, '南非', .5, [mark])).toBeTruthy()
      for (const country of ['美国', '加拿大', '墨西哥', '纳米比亚']) expect(calculateLogisticsFee(rule, country, .5, [mark])).toBeNull()
      if (live) {
        const relation = live.relations.find(r => r.channel === channel.channelName)!
        const key = `${live.id}::极通环球::${relation.channelCode || relation.channel}`
        const policies = finance['channel-policies'].payload as FinanceChannelPolicy[]
        expect(financeAuthorizedChannelKeys(policies, mark, '南非').has(key)).toBe(allowed)
        for (const p of policies) for (const c of p.countryRules) if (c.allowedChannels.includes(key)) {
          expect(c.country).toBe('南非')
          expect(attributes).toContain(p.category)
        }
        const taxes = normalizeFinanceTaxSettings(finance['tax-settings'].payload)
        expect(calculateFinanceQuoteTax(taxes, '南非', '极通环球', 99, { channelKey: key, weightKg: .5, usdCny: 6.7, eurUsd: 1.1 }))
          .toMatchObject({ configured: true, included: true, taxUsd: 0, feeMode: 'exempt' })
      }
    }
    for (const mark of attributes) {
      for (const w of [0, -1, 15.000001]) expect(calculateLogisticsFee(rule, '南非', w, [mark])).toBeNull()
      for (let g = 1; g <= 15000; g++) {
        const i = [200, 500, 1000, 5000, 10000, 15000].findIndex(limit => g <= limit)
        const rate = (special ? [125,123,120,120,120,120] : [135,133,130,130,130,130])[i]!
        const fee = (special ? [36,30,30,28,28,28] : [38,32,32,28,28,28])[i]!
        const total = (Math.round(Math.max(g, 100) * rate / 10) + fee * 100) / 100
        const actual = calculateLogisticsFee(rule, '南非', g / 1000, [mark])
        if (actual?.total !== total || actual.chargeWeightKg !== Math.max(g, 100) / 1000) throw new Error(`${mark} ${g}g: ${actual?.total} != ${total}`)
      }
    }
  }
}, 90000)

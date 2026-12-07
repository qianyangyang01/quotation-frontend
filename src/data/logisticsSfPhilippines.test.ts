import { expect, it } from 'vitest'
import { calculateLogisticsFee, type LogisticsRule } from './logistics'
import { normalizeLogisticsPriceRow } from './logisticsRepository'

it('uses the SF discounted first 100 g and each additional started 100 g for the selected ZIP or zone', () => {
  const zones = [
    ['PH-1', '1006', 1380, 500], ['PH-2', '2818', 1380, 550],
    ['PH-3', '5610', 1564, 750], ['PH-4', '8604', 1748, 800],
  ] as const
  const rule: LogisticsRule = {
    id: 1, name: '国际电商专递-CD', englishName: '', type: '专线', currency: 'CNY', published: '', status: '启用',
    dates: '', users: '', phoneRequired: false, areaCount: 1, priceRowCount: 4, billingVerified: true,
    relations: [{ carrier: '顺丰', channel: '国际电商专递-CD', channelCode: 'CD', discounts: '' }],
    prices: zones.map(([zoneName, zonePostalCode, first, next]) => normalizeLogisticsPriceRow({
      pricingModel: 'sf-ph-first-next-100g', sourceSheet: '国际电商专递-CD', countryCode: 'PH', areaName: '菲律宾',
      weightFromKg: 0, weightToKg: 30, weightFromInclusive: false, weightToInclusive: true,
      billingStepKg: .1, minChargeWeightKg: .1, firstWeightKg: .1, nextWeightKg: .1,
      firstWeightPrice: first / 100, nextWeightPrice: next / 100, zoneName, zonePostalCode,
    })),
  }
  const quote = (region: string, grams: number) => calculateLogisticsFee(rule, '菲律宾', grams / 1000, ['普货'], undefined, region)
  for (const [zone, zip, first, next] of zones) {
    for (const grams of [1, 99, 100, 101, 199, 200, 201, 29999, 30000]) {
      const total = (first + (Math.ceil(grams / 100) - 1) * next) / 100
      expect(quote(zip, grams)?.total).toBe(total)
      expect(quote(zone, grams)?.total).toBe(total)
    }
    expect(quote(zip, 30001)).toBeNull()
    expect(quote(zip, 0)).toBeNull()
  }
  for (const invalid of ['', '0000', 'abc', 'PH-5']) expect(quote(invalid, 100)).toBeNull()
})

import { expect, it } from 'vitest'
import { batchDetails } from './logisticsBatchDetails'
import { batchExportFixture } from './logisticsBatchExport.fixture'
import { prepareBatchExport, type ExportPrice } from './logisticsBatchExport'
import { allCountryPriceUpdateGroups } from './logisticsUpdateOverview'

async function compare(before: Partial<ExportPrice>, after: Partial<ExportPrice>) {
  const s = batchExportFixture()
  const [base, next] = s.versions
  const row = { countryCode: 'DE', weightFromKg: 0.05, weightFromInclusive: true, weightToKg: 10, pricePerKg: 69, registrationFee: 25 }
  const channel = s.channels[0]!
  s.channels = [channel]
  s.versions = [base!, next!].map((v,i) => ({
    ...v, channel: channel.id, id: 'v' + i, number: i + 1, status: i ? 'published' : 'superseded',
    publishedAt: '2026-12-2'+i+'T02:00:00Z', baseVersionId: i ? 'v0' : '', importBatchId: null,
    preparedPrices: { 'DE|1': { 全国统一: { price: 94, chargeWeight: 1, rate: 69, model: 'per-kg', intervalPrice: null, fee: 25, reason: '' } } },
    publicationBatchId: i ? 'b'.repeat(32) : undefined, rows: [],
  }))
  channel.current = 'v1'
  const batch = allCountryPriceUpdateGroups(s,1)[0]!
  expect(batch.rows[0]?.change).toBe(0)
  const data = await prepareBatchExport(s,batch,async v => [{...row,...(v.id === 'v0' ? before : after)}])
  return batchDetails(data.rows)
}
it('shows a minimum even if the 1kg trial is unchanged', async () => {
  const result = await compare({}, { minChargeWeightKg: 0.05 })
  expect(result).toMatchObject([{kind:'changed',changes:[{label:'起重',before:'未设置',after:'50g'}]}])
})
it('shows a gap repair only once, retaining both actual endpoints', async () => {
  const result = await compare({weightFromKg:5.001}, {weightFromKg:2.001})
  expect(result).toMatchObject([{kind:'changed',changes:[{label:'重量区间',before:'[5001g, 10000g]',after:'[2001g, 10000g]'}]}])
})
it('lists both fee changes and boundary inclusion with the correct units', async () => {
  const result = await compare({weightFromInclusive:false}, {pricePerKg:68, registrationFee:26})
  expect(result).toHaveLength(1)
  expect(result[0]?.changes).toEqual([
    {label:'重量区间',before:'(50g, 10000g]',after:'[50g, 10000g]'},
    {label:'公斤价',before:'¥69',after:'¥68'}, {label:'每票费',before:'¥25',after:'¥26'},
  ])
})
it('keeps missing values distinct from zero and leaves identical rows unchanged', async () => {
  expect((await compare({},{}))[0]?.kind).toBe('same')
  expect((await compare({pricePerKg:undefined},{pricePerKg:0}))[0]?.changes[0]).toEqual({label:'公斤价',before:'未记录',after:'0'})
})

// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, nextTick, type App } from 'vue'
import type { Batch } from '@/data/logisticsRebuild'

const mocks = vi.hoisted(() => ({ batch: vi.fn(), publish: vi.fn(), retry: vi.fn(), evidence: vi.fn(), original: vi.fn() }))
vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }), useRouter: () => ({ replace: vi.fn() }) }))
vi.mock('@/components/logistics/CompanyChannelDirectory.vue', () => ({ default: { render: () => null } }))
vi.mock('@/data/publishedLogisticsRepository', () => ({ invalidatePublishedLogisticsCache: vi.fn() }))
vi.mock('@/data/logisticsRebuild', async importOriginal => {
  const actual = await importOriginal<typeof import('@/data/logisticsRebuild')>()
  const dataset = { id: 'dataset', name: '当前库', status: 'active', revision: 1, created_at: '' }
  return { ...actual, logisticsRebuild: { ...actual.logisticsRebuild,
    datasets: async () => [dataset],
    workspace: async () => ({ dataset, providers: [], channels: [], versions: [] }),
    batch: mocks.batch, publishReady: mocks.publish, retry: mocks.retry, evidence: mocks.evidence, original: mocks.original,
    publishProgress: async () => ({ batchId: 'batch', publishedVersionIds: [] }),
  } }
})
import LogisticsWorkspaceView from './LogisticsWorkspaceView.vue'

function batch(token = 'v4'): Batch {
  return { id: 'batch', dataset_id: 'dataset', status: 'completed', phase: 'review', created_at: '', payload: {
    progress: 100, files: [{ name: '新增渠道.xlsx' }], results: [{ providerName: '燕文', channelName: '新渠道', channelId: 'new', versionId: 'draft', status: 'draft', pricingReady: true, errors: 0, priceRows: 1, summary: {} }],
    coverage: { token, existingChannels: 1, coveredChannels: 0, missingCount: 1, partial: true, missingChannels: [{ channelId: 'old', providerName: '燕文', channelName: '燕文化妆品专线', versionId: token, versionNumber: 4, sourceFile: '9月10日报价.xlsx' }] },
  } }
}
let app: App | undefined
afterEach(() => { app?.unmount(); app = undefined; document.body.innerHTML = ''; sessionStorage.clear(); vi.clearAllMocks() })

async function mountBatch(value: Batch) {
  sessionStorage.setItem('milano.logistics.active-batch.dataset', 'batch')
  mocks.batch.mockResolvedValue(value)
  const host = document.createElement('div'); document.body.append(host)
  app = createApp(LogisticsWorkspaceView); app.mount(host)
  await vi.waitFor(() => expect(host.textContent).toContain('物流价格批量审核'))
  return host
}

describe('partial logistics import review UI', () => {
  it('ignores legacy effective-date confirmation flags when publishing reviewed prices', async () => {
    sessionStorage.setItem('milano.logistics.active-batch.dataset', 'batch')
    const value = batch()
    value.payload.coverage = { token: 'all', existingChannels: 0, coveredChannels: 0, missingCount: 0, partial: false, missingChannels: [] }
    Object.assign(value.payload.results[0]!, { effectiveDateRequiresConfirmation: true, effectiveDateWarning: '原表生效时间为 2099-10-20 00:00，尚未到生效时间' })
    mocks.batch.mockResolvedValue(value); mocks.publish.mockRejectedValue(new Error('请求已检查'))
    const host = document.createElement('div'); document.body.append(host)
    app = createApp(LogisticsWorkspaceView); app.mount(host)
    await vi.waitFor(() => expect(host.textContent).toContain('一键发布 1 个可用渠道'))
    const button = () => host.querySelector<HTMLButtonElement>('.publish-all')!
    const note = host.querySelector<HTMLInputElement>('input[placeholder="填写价格来源和审核结论"]')!
    note.value = '已核对价格'; note.dispatchEvent(new Event('input', { bubbles: true })); await nextTick()
    expect(button().disabled).toBe(false)
    expect(host.textContent).not.toContain('已向物流商确认上述渠道')
    button().click(); await vi.waitFor(() => expect(mocks.publish).toHaveBeenCalledOnce())
    expect(mocks.publish.mock.calls[0]?.[1]).toEqual([expect.objectContaining({ versionId: 'draft', reviewConfirmed: false })])
  })
  it('blocks publication until acknowledged, resets on refresh, and sends the reviewed scope', async () => {
    sessionStorage.setItem('milano.logistics.active-batch.dataset', 'batch')
    mocks.batch.mockResolvedValue(batch())
    mocks.publish.mockRejectedValue(new Error('测试到请求边界'))
    const host = document.createElement('div'); document.body.append(host)
    app = createApp(LogisticsWorkspaceView); app.mount(host)
    await vi.waitFor(() => expect(host.textContent).toContain('燕文化妆品专线'))
    const button = () => [...host.querySelectorAll<HTMLButtonElement>('button')].find(el => el.textContent?.includes('一键发布 1 个可用渠道'))!
    const note = host.querySelector<HTMLInputElement>('input[placeholder="填写价格来源和审核结论"]')!
    note.value = '本次仅新增渠道'; note.dispatchEvent(new Event('input', { bubbles: true })); await nextTick()
    expect(button().disabled).toBe(true)
    expect(host.textContent).toContain('9月10日报价.xlsx')
    const confirm = () => host.querySelector<HTMLInputElement>('.import-coverage input[type="checkbox"]')!
    confirm().click(); await nextTick(); expect(button().disabled).toBe(false)
    mocks.batch.mockResolvedValue(batch('v5'))
    ;[...host.querySelectorAll<HTMLButtonElement>('button')].find(el => el.textContent === '重新核对覆盖范围')!.click()
    await vi.waitFor(() => expect(confirm().checked).toBe(false))
    expect(button().disabled).toBe(true)
    confirm().click(); await nextTick(); button().click()
    await vi.waitFor(() => expect(mocks.publish).toHaveBeenCalledOnce())
    expect(mocks.publish.mock.calls[0]?.[4]).toEqual({ coverageToken: 'v5', partialUpdateConfirmed: true })
  })
})

describe('filtered logistics import feedback', () => {
  function unmatchedReport(): NonNullable<Batch['payload']['fileReports']>[number] {
    return { fileName: '容鼎10月19日.xlsx', status: 'filtered', sheets: [{ name: '美国商派', status: 'filtered', channelMatches: [{ providerName: '容鼎', channelName: '美国标准DDP专线-普货A(SP)', sourceRow: 22, status: 'filtered', reason: '渠道未登记或未登记该名称别名' }] }] }
  }
  it('shows a prominent no-update reason and no completed publication for zero matches', async () => {
    const value = batch(); value.payload.results = []; value.payload.files = [{ name: '容鼎10月19日.xlsx' }]; value.payload.fileReports = [unmatchedReport()]
    const host = await mountBatch(value)
    const alert = host.querySelector('.filtered-import-file[role="alert"]')!
    expect(alert.textContent).toContain('容鼎10月19日.xlsx')
    expect(alert.textContent).toContain('未匹配到可用的公司渠道，未生成价格草稿、未更新运费')
    expect(host.textContent).not.toContain('首重续重已过滤')
    expect(host.textContent).not.toContain('本批渠道检查通过')
    expect(host.querySelector('.review-steps > span:last-child')?.classList.contains('done')).toBe(false)
    expect(host.querySelector<HTMLDetailsElement>('.batch-channel-matches')?.open).toBe(true)
    expect(host.querySelector<HTMLDetailsElement>('.batch-source-files')?.open).toBe(true)
    expect(host.querySelector<HTMLButtonElement>('.publish-all')?.disabled).toBe(true)
    expect(mocks.publish).not.toHaveBeenCalled()
  })
  it('names an unmatched file while retaining review results for the other file', async () => {
    const value = batch(); value.payload.files.push({ name: '容鼎10月19日.xlsx' }); value.payload.fileReports = [{ fileName: '新增渠道.xlsx', status: 'parsed' }, unmatchedReport()]
    const host = await mountBatch(value)
    expect(host.querySelector('.filtered-import-file[role="alert"]')?.textContent).toContain('容鼎10月19日.xlsx')
    expect(host.querySelector('.batch-results-table')?.textContent).toContain('新渠道')
    expect(host.querySelector('.review-publish-bar')?.textContent).toContain('1 个文件需处理')
    expect(host.querySelector<HTMLButtonElement>('.publish-all')?.disabled).toBe(true)
    expect(mocks.publish).not.toHaveBeenCalled()
  })
  it('keeps genuine first-next exclusions informational and never marks an empty batch as published', async () => {
    const value = batch(); value.payload.results = []; value.payload.fileReports = [{ fileName: '首重续重.xlsx', status: 'filtered', sheets: [{ name: '首重价格', status: 'filtered', filteredFirstNextRows: [3, 4] }] }]
    const host = await mountBatch(value)
    expect(host.querySelector('.filtered-import-file[role="status"]')?.textContent).toContain('首重续重价格已过滤')
    expect(host.querySelector('.filtered-import-file[role="alert"]')).toBeNull()
    expect(host.querySelector('.review-steps > span:last-child')?.classList.contains('done')).toBe(false)
    expect(host.querySelector<HTMLButtonElement>('.publish-all')?.disabled).toBe(true)
  })
  it('does not mark identity conflicts complete when the other imported channel is unchanged', async () => {
    const value = batch(); value.payload.results[0]!.status = 'unchanged'
    value.payload.fileReports = [{ fileName: '渠道归属冲突.xlsx', status: 'match-pending', sheets: [{ name: '价格', status: 'match-pending', channelMatches: [{ providerName: '容鼎', channelName: '冲突渠道', sourceRow: 22, status: 'ambiguous', reason: '产品代码与渠道名称指向不同渠道' }] }] }]
    const host = await mountBatch(value)
    expect(host.querySelector('.filtered-import-file[role="alert"]')?.textContent).toContain('渠道归属待确认')
    expect(host.querySelector('.review-steps > span:last-child')?.classList.contains('done')).toBe(false)
    expect(host.querySelector('.review-publish-bar')?.textContent).toContain('1 个文件需处理')
    expect(host.textContent).not.toContain('本批渠道检查通过')
    expect(host.querySelector<HTMLDetailsElement>('.batch-channel-matches')?.open).toBe(true)
    expect(host.querySelector<HTMLDetailsElement>('.batch-file-list > details')?.open).toBe(true)
    expect(host.querySelector<HTMLButtonElement>('.publish-all')?.disabled).toBe(true)
  })
})

describe('logistics file failures and retry', () => {
  function failedBatch(): Batch {
    const value = batch()
    value.status = value.phase = 'failed'
    value.payload.results = []
    value.payload.coverage = { token: 'none', existingChannels: 0, coveredChannels: 0, missingCount: 0, partial: false, missingChannels: [] }
    value.payload.files = [{ name: '顺丰.xlsx', lifecycleStatus: 'failed' }]
    value.payload.fileReports = [{ fileName: '顺丰.xlsx', status: 'failed', message: '文件解析失败，请核对模板或解析证据' }]
    return value
  }
  it('puts a legacy file failure first without suggesting coverage or a filter problem', async () => {
    const host = await mountBatch(failedBatch())
    const alert = host.querySelector('.import-problems[role="alert"]')!
    expect(alert.textContent).toContain('顺丰.xlsx')
    expect(alert.textContent).toContain('文件解析失败，请核对模板或解析证据')
    expect(alert.textContent).toContain('现行运费未变')
    expect(host.querySelector('.import-coverage,.batch-results-table,.publish-all,.batch-status-overview')).toBeNull()
    expect(host.querySelector('.review-steps .done')).toBeNull()
    expect(host.querySelector<HTMLDetailsElement>('.batch-source-files')?.open).toBe(true)
    expect(host.querySelector<HTMLDetailsElement>('.batch-file-list details')?.open).toBe(true)
    host.querySelector<HTMLButtonElement>('.batch-file-list button')!.click()
    await vi.waitFor(() => expect(mocks.original).toHaveBeenCalledWith('batch', 0))
  })
  it('shows an adapter error with its cell, action and evidence while preserving a valid channel and its coverage confirmation', async () => {
    const value = batch()
    value.payload.files[0] = { name: '顺丰.xlsx', lifecycleStatus: 'failed' }
    value.payload.fileReports = [{
      fileName: '顺丰.xlsx', status: 'template-pending', sourceEvidence: { sha256: 'hash' },
      sheets: [
        { name: '服装专线', status: 'parsed', priceRows: 4 },
        { name: '国际电商专递-CD', status: 'blocked', templateStatus: 'adapter-required', errorLocation: 'L123', message: '折后续重无效', errorAction: '请核对续重折扣。' },
      ],
    }]
    value.payload.results.push({ channelName: '国际电商专递-CD', providerName: '顺丰', status: 'blocked', priceRows: 0, errors: 1 })
    const host = await mountBatch(value)
    const alert = host.querySelector('.import-problems')!
    for (const detail of ['顺丰.xlsx', '国际电商专递-CD', 'L123', '折后续重无效', '请核对续重折扣。', '重新上传']) expect(alert.textContent).toContain(detail)
    expect(host.querySelector('.retry-import')).toBeNull()
    expect(host.querySelector('.review-steps .done')).toBeNull()
    expect(host.querySelector('.batch-results-table')?.textContent).toContain('新渠道')
    expect(host.querySelector('.batch-results-table')?.textContent).toContain('0 条价格')
    const buttons = host.querySelectorAll<HTMLButtonElement>('.batch-file-list button')
    buttons[1]!.click()
    await vi.waitFor(() => expect(mocks.evidence).toHaveBeenCalledWith('batch', 0))
    const publish = host.querySelector<HTMLButtonElement>('.publish-all')!
    expect(publish.textContent).toContain('1 个可用渠道')
    const note = host.querySelector<HTMLInputElement>('input[placeholder="填写价格来源和审核结论"]')!
    note.value = '仅发布正常渠道'
    note.dispatchEvent(new Event('input', { bubbles: true }))
    await nextTick()
    expect(publish.disabled).toBe(true)
    host.querySelector<HTMLInputElement>('.import-coverage input')!.click()
    await nextTick()
    expect(publish.disabled).toBe(false)
    expect(mocks.publish).not.toHaveBeenCalled()
  })
  it('does not offer a retry for a cached template even when the whole batch failed', async () => {
    const value = failedBatch()
    value.payload.fileReports = [{ fileName: '顺丰.xlsx', status: 'template-pending', sheets: [
      { name: '价格表', status: 'blocked', templateStatus: 'adapter-required', message: '第 120 行表头不符' },
    ] }]
    const host = await mountBatch(value)
    expect(host.querySelector('.import-problems')?.textContent).toContain('第 120 行表头不符')
    expect(host.textContent).not.toContain('重试')
    expect(host.textContent).toContain('重新上传')
  })
  it('handles adapter-required sheets on older reports and a separate retryable failure in the same batch', async () => {
    const value = batch()
    value.payload.files.push({ name: '运费.xlsx' })
    value.payload.fileReports = [
      { fileName: '新增渠道.xlsx', status: 'parsed', sheets: [{ name: '未识别', status: 'blocked', templateStatus: 'adapter-required', message: 'K12 缺失', errorLocation: 'K12' }] },
      { fileName: '运费.xlsx', status: 'interrupted', message: '服务中断' },
    ]
    const host = await mountBatch(value)
    expect(host.querySelectorAll('.import-problems article')).toHaveLength(2)
    expect(host.querySelector('.import-problems')?.textContent?.match(/K12/g)).toHaveLength(1)
    expect(host.querySelector('.retry-import')).not.toBeNull()
    expect(host.querySelector('.review-publish-bar')?.textContent).toContain('2 个文件需处理')
  })
  it('only submits once and hides old failures while queued', async () => {
    const value = failedBatch()
    const host = await mountBatch(value)
    mocks.retry.mockResolvedValue({ ...value, status: 'queued', phase: 'queued' })
    const retry = host.querySelector<HTMLButtonElement>('.retry-import')!
    retry.click()
    retry.click()
    await vi.waitFor(() => expect(host.querySelector('.review-progress')).not.toBeNull())
    expect(mocks.retry).toHaveBeenCalledExactlyOnceWith('batch')
    expect(host.querySelector('.retry-import,.import-problems,.publish-all')).toBeNull()
    expect(host.querySelector('.review-progress')?.textContent).not.toContain('100%')
  })
  it('rechecks the batch before retrying an interruption with no per-file report', async () => {
    const value = failedBatch()
    value.phase = value.status = 'interrupted'
    value.payload.fileReports = []
    value.payload.error = '解析进程已中断'
    const host = await mountBatch(value)
    expect(host.querySelector('.import-problems')?.textContent).toContain('解析进程已中断')
    mocks.batch.mockResolvedValue(batch())
    host.querySelector<HTMLButtonElement>('.retry-import')!.click()
    await vi.waitFor(() => expect(host.querySelector('.batch-results-table')?.textContent).toContain('新渠道'))
    expect(mocks.retry).not.toHaveBeenCalled()
  })
  it('does not submit an expired retry after the page was left open', async () => {
    const host = await mountBatch(failedBatch())
    const expired = failedBatch()
    expired.payload.files[0]!.retentionUntil = '2020-01-01T00:00:00Z'
    mocks.batch.mockResolvedValue(expired)
    host.querySelector<HTMLButtonElement>('.retry-import')!.click()
    await vi.waitFor(() => expect(host.querySelector('.retry-import')).toBeNull())
    expect(mocks.retry).not.toHaveBeenCalled()
  })
  it.each(['expired', 'deleted', 'delete-pending'])('prevents retry or download of an unavailable source (%s)', async state => {
    const value = failedBatch()
    if (state === 'expired') value.payload.fileReports![0]!.retentionUntil = '2020-01-01T00:00:00Z'
    else value.payload.files[0]!.lifecycleStatus = state
    const host = await mountBatch(value)
    expect(host.querySelector('.retry-import')).toBeNull()
    expect(host.querySelector('.import-problems')?.textContent).toContain('重新上传')
    expect(host.querySelector<HTMLButtonElement>('.batch-file-list button')?.disabled).toBe(true)
  })
})

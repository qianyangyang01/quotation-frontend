import {notifyLogisticsPriceChange} from './logisticsPriceEvents'
// Optional display notification must never alter the outcome of a business request.
function withPriceDisplay<T>(result:T,notify:()=>void):T {try{notify()}catch{/* display only */}return result}
import { api, downloadFile, idempotencyKey } from '@/services/http'
import { resumableLogisticsUpload } from '@/services/logisticsResumableUpload'
import type { ImportCoverage } from './logisticsImportCoverage'

export type Dataset = { id: string; name: string; status: 'active' | 'preparing' | 'archived'; revision: number; created_at: string }
export type SourceIssue = { row: number; sourceSheet?: string; sourceRows?: number[]; relatedSourceSheet?: string; relatedSourceRow?: number; rawValues?: Record<string, unknown>; sourceEvidence?: Array<{ row: number; rawValues: Record<string, unknown> }>; field: string; message: string; level: string; code?: string; rowKey?: string; relatedRowKey?: string; suggestedFields?: Partial<Price> }
export type Price = {
  sourceOriginalRate?: string; sourceOriginalRateCell?: string; sourceSettlementRate?: string; sourceSettlementRateCell?: string
  sourceDiscount?: string; sourceDiscountCell?: string; sourceRateWarning?: string; sourceExpectedRate?: string
  areaName: string; countryCode: string; weightFromKg: number; weightToKg: number
  minChargeWeightKg?: number
  weightFromInclusive?: boolean; weightToInclusive?: boolean; pricePerKg?: number; registrationFee?: number
  firstWeightPrice?: number; firstWeightKg?: number; nextWeightPrice?: number; nextWeightKg?: number; intervalPrice?: number
  sourceSheet?: string; sourceRow?: number; notes?: string; pendingReason?: string; blockingReason?: string; reviewWarning?: string; pricingModel?: string; currency?: string
  zoneName?: string; originRegion?: string; sourceOriginRegion?: string; rowKey?: string; routeKey?: string; sourceProductCode?: string; sourceFeeLabel?: string
  etaMinDays?: number; etaMaxDays?: number; etaSource?: string; etaStatus?: string
  providerName?: string; channelName?: string; versionId?: string; versionNumber?: number; quoteReady?: boolean
}
// Price rows contain scalar fields; copying each row also unwraps Vue proxies.
export function clonePriceRows(rows: Price[]): Price[] { return rows.map(row => ({ ...row })) }
export type Provider = { id: string; name: string; code?: string; enabled?: boolean; datasetId?: string; _version?: number }
export type Channel = {
  id: string; providerId: string; name: string; providerName: string; code: string; channelKey: string; currentVersionId: string | null; quoteReady: boolean
  type?: string; logisticsAttribute?: string; enabled?: boolean; archived?: boolean; updatedAt?: string; _version?: number
}
export type DiffKind = 'added' | 'price' | 'rule' | 'range' | 'removed' | 'unchanged'
export type DiffChange = { field: string; kind?: 'price' | 'rule' | 'range'; price?: boolean; before: unknown; after: unknown; delta?: number; percentChange?: number | null }
export type Diff = { key: string; type: DiffKind | string; kinds?: DiffKind[]; row: Price; previous?: Price; changes: DiffChange[] }
export type MissingEtaRoute = { routeKey: string; status: 'missing' | 'partial' | 'conflict'; areaName: string; countryCode: string; zoneName?: string; originRegion?: string; sourceOriginRegion?: string; sourceProductCode?: string; sourceSheet?: string; sourceRow?: number }
export type Version = { id: string; channelId: string; versionNumber: number; status: string; fileName: string; fingerprint: string; effectiveDateWarning?: string; effectiveDateRequiresConfirmation?: boolean; pricingReady?: boolean; quoteReady?: boolean; etaReady?: boolean; etaMissingCount?: number; errors: number; rowCount?: number; countryCount?: number; rows?: Price[]; issues?: SourceIssue[]; diffRows?: Diff[]; missingEtaRoutes?: MissingEtaRoute[]; blockingReasons?: string[]; reviewWarnings?: string[]; summary: Record<string, number>; basePublishedVersionId?: string; batchId?: string; sourceFileIndex?: number; importedAt?: string; importedBy?: string; publishedAt?: string; publishedBy?: string; auditNote?: string }
export type Workspace = { dataset: Dataset; providers: Provider[]; channels: Channel[]; versions: Version[] }
export type BatchResult = { sourceFileIndex?: number; channelId?: string; channelName: string; providerName: string; versionId?: string; status: string; message?: string; errors?: number; effectiveDateWarning?: string; effectiveDateRequiresConfirmation?: boolean; pricingReady?: boolean; etaReady?: boolean; etaMissingCount?: number; priceRows?: number; pendingReasons?: string[]; missingEtaRoutes?: MissingEtaRoute[]; blockingReasons?: string[]; reviewWarnings?: string[]; basePublishedVersionId?: string; summary?: Record<string, number>; issues?: SourceIssue[] }
type ImportReason = { message?: string; errorLocation?: string | null; errorAction?: string | null }
export type ImportFileReport = ImportReason & {
  parserVersion?: string
  sfRateChecks?: Array<{ channelName: string; rows: import('./sfRateAudit').RateCheck[] }>
  fileName: string; originalFileName?: string; fileIndex?: number; status: string; retentionUntil?: string
  sourceEvidence?: { sha256: string }
  sheets?: Array<ImportReason & {
    name: string; status: string; templateStatus?: string; priceRows?: number; errors?: number
    channelMatches?: Array<{ providerName: string; channelName: string; sourceRow: number; status: string; reason: string }>
    filteredFirstNextRows?: number[]; filteredOtherRows?: Array<{ row: number; reason: string }>
  }>
}
export type Batch = { id: string; dataset_id: string; status: string; phase: string; created_at: string; payload: { coverage?: ImportCoverage; scopeRevision?: number; matchedChannels?: number; filteredChannels?: number; ambiguousChannels?: number; progress: number; elapsedMs?: number; error?: string; etaReady?: boolean; etaMissingCount?: number; missingEtaRoutes?: Array<MissingEtaRoute & { providerName?: string; channelName?: string }>; blockingReasons?: string[]; reviewWarnings?: string[]; totalFiles?: number; processedFiles?: number; currentFileIndex?: number; currentFileName?: string; totalChannels?: number; processedChannels?: number; currentChannelName?: string
  files: Array<{ name: string; originalName?: string; size?: number; sha256?: string; lifecycleStatus?: string; retentionUntil?: string; deletedAt?: string; deleteError?: string }>
  fileReports?: ImportFileReport[]; results: BatchResult[]
} }
export type BatchSummary = Pick<Batch, 'id' | 'status' | 'phase' | 'created_at'> & { progress: number; files: Array<{ name: string }> }
export type Mapping = { oldChannelId: string; oldName: string; newChannelId: string; status: string; candidates: Channel[] }
export type Cutover = { previewToken: string; sourceDatasetId: string; targetDatasetId: string; readyChannels: number; requiredReady: boolean; requiredConfirmed: boolean; requiredCount: number; requiredNotReady: Channel[]; unmappedChannels: number; mappings: Mapping[]; pendingChannels: Channel[]; draftsToReprice?: number; bindingChanges?: Array<{ kind: string; id: string; path: string; before: string; after: string; status: string }> }
export type PricePage = { items: Price[]; total: number; page: number; size: number; totalPages: number }
export type RequiredChannels = { revision: number; confirmed: boolean; note?: string; confirmedBy?: string; confirmedAt?: string; channelIds: string[]; channels: Array<Channel & { archived?: boolean; countries: string[]; zones: string[]; priceRows: number; pendingReasons: string[] }> }
export type BillingAcceptance = { versionId: string; fingerprint: string; engineVersion: string; pricePublished: boolean; quoteReady: boolean; unsupportedReasons: string[]; records: Array<{ kind: string; reviewed_by: string; reviewed_at: string; engine_version: string }> }
export type BatchPublishSelection = { channelId: string; versionId: string; removalConfirmed: boolean; reviewConfirmed: boolean; effectiveDateConfirmed?: boolean }
export type BatchPublishResult = { providerId: string; count: number; published: Array<{ id: string; channelId: string; versionNumber: number; status: string; quoteReady: boolean }> }
export type ReadyPublishResult = { coverage?: ImportCoverage; batchId: string; publishedCount: number; skippedCount: number; failedCount: number; published: Array<{ versionId: string; channelId: string; providerName: string; channelName: string; message: string }>; skipped: Array<{ versionId: string; channelName: string; reason: string }>; failed: Array<{ versionId: string; channelName: string; reason: string }> }
export type RowCorrection = { rowKey: string; rowIndex?: number; fields: Partial<Pick<Price, 'weightFromKg' | 'weightToKg' | 'weightFromInclusive' | 'weightToInclusive' | 'pricePerKg' | 'registrationFee' | 'firstWeightKg' | 'firstWeightPrice' | 'nextWeightKg' | 'nextWeightPrice' | 'intervalPrice'>> }
export type EtaCorrection = { routeKey: string; etaMinDays: number; etaMaxDays: number }
export type LogisticsAdjustmentStatus = 'published' | 'pending'

export function buildPriceCorrections(rows: Price[], snapshot: Price[]): RowCorrection[] {
  const keys = ['weightFromKg', 'weightToKg', 'weightFromInclusive', 'weightToInclusive', 'pricePerKg', 'registrationFee', 'intervalPrice'] as const
  if (rows.length !== snapshot.length) throw new Error('价格行已变化，请刷新后重试')
  return rows.flatMap((row, rowIndex) => {
    const before = snapshot[rowIndex]
    if (!before || !row.rowKey || row.rowKey !== before.rowKey) throw new Error('价格行已变化，请刷新后重试')
    const fields: RowCorrection['fields'] = {}
    for (const key of keys) if (row[key] !== before[key] && (typeof row[key] === 'number' || typeof row[key] === 'boolean')) Object.assign(fields, { [key]: row[key] })
    return Object.keys(fields).length ? [{ rowKey: row.rowKey, rowIndex, fields }] : []
  })
}

export function buildEtaCorrections(rows: Price[], snapshot: Price[]): EtaCorrection[] {
  const changes = new Map<string, EtaCorrection>()
  for (const [index, row] of rows.entries()) {
    const before = snapshot[index]
    if (!before || !row.routeKey || (row.etaMinDays === before.etaMinDays && row.etaMaxDays === before.etaMaxDays)) continue
    if (!Number.isInteger(row.etaMinDays) || !Number.isInteger(row.etaMaxDays) || Number(row.etaMinDays) <= 0 || Number(row.etaMaxDays) < Number(row.etaMinDays) || Number(row.etaMaxDays) > 365) throw new Error('时效必须填写有效的最早和最晚天数')
    changes.set(row.routeKey, { routeKey: row.routeKey, etaMinDays: Number(row.etaMinDays), etaMaxDays: Number(row.etaMaxDays) })
  }
  return [...changes.values()]
}

export function logisticsAdjustmentStatus(channel: Pick<Channel, 'id' | 'currentVersionId'>, versions: Array<Pick<Version, 'channelId' | 'status'>>, hasPendingImport = false): LogisticsAdjustmentStatus {
  const hasDraft = versions.some(version => version.channelId === channel.id && version.status === 'draft')
  return channel.currentVersionId && !hasDraft && !hasPendingImport ? 'published' : 'pending'
}
export const LOGISTICS_MAX_FILES = 30
export const LOGISTICS_MAX_FILE_BYTES = 100 * 1024 * 1024
export const LOGISTICS_MAX_BATCH_BYTES = 500 * 1024 * 1024
const root = '/logistics/rebuild'
export const logisticsRebuild = {
  required: (id: string) => api.get<RequiredChannels>(`${root}/datasets/${id}/required-channels`),
  saveRequired: (id: string, input: { revision: number; confirmed: boolean; channelIds: string[]; note: string }, key: string) => api.put<RequiredChannels>(`${root}/datasets/${id}/required-channels`, input, { 'Idempotency-Key': key }),
  billing: (id: string) => api.get<BillingAcceptance>(`${root}/versions/${id}/billing-acceptance`),
  approveBilling: (id: string, input: unknown, key: string) => api.post<BillingAcceptance>(`${root}/versions/${id}/billing-acceptance`, input, key).then(result=>withPriceDisplay(result,()=>{if(result.pricePublished&&result.quoteReady)notifyLogisticsPriceChange('published','billing:'+id+':'+key)})),
  datasets: () => api.get<Dataset[]>(`${root}/datasets`),
  create: (name: string) => api.post<Dataset>(`${root}/datasets`, { name }, idempotencyKey('dataset')),
  workspace: (id: string) => api.get<Workspace>(`${root}/datasets/${id}/workspace`),
  prices: (id: string, filters: URLSearchParams) => api.get<PricePage>(`${root}/datasets/${id}/prices?${filters}`),
  batches: (id: string) => api.get<BatchSummary[]>(`${root}/datasets/${id}/imports`),
  batch: (id: string) => api.get<Batch>(`${root}/imports/${id}`).then(result=>withPriceDisplay(result,()=>{if(result.status==='completed')notifyLogisticsPriceChange('imported',result.id+':'+result.payload.results.map(r=>r.versionId||'').sort().join(','))})),
  publishProgress: (id: string) => api.get<{ batchId: string; publishedVersionIds: string[] }>(`${root}/imports/${id}/publish-progress`),
  upload: resumableLogisticsUpload,
  retry: (id: string) => api.post<Batch>(`${root}/imports/${id}/retry`),
  version: (id: string) => api.get<Version>(`${root}/versions/${id}`),
  patchRows: (version: Version, changes: RowCorrection[], etaChanges: EtaCorrection[] = []) => api.patch<Version>(`${root}/versions/${version.id}/rows`, { fingerprint: version.fingerprint, changes, etaChanges, revalidate: true }),
  review: (version: Version, note: string, removalConfirmed: boolean, reviewConfirmed: boolean, key: string, effectiveDateConfirmed = false) => api.post<Version>(`${root}/channels/${version.channelId}/versions/${version.id}/review`, { note, removalConfirmed, reviewConfirmed, effectiveDateConfirmed }, key).then(result=>withPriceDisplay(result,()=>{if(result.status==='published')notifyLogisticsPriceChange('published',result.id)})),
  publishProvider: (providerId: string, selections: BatchPublishSelection[], note: string, key: string) => api.post<BatchPublishResult>(`/logistics/providers/${providerId}/versions/publish-batch`, { selections, note }, key).then(result=>withPriceDisplay(result,()=>{if(result.count>0)notifyLogisticsPriceChange('published',result.published.map(v=>v.id).sort().join(','))})),
  publishReady: (batchId: string, selections: BatchPublishSelection[], note: string, key: string, coverage: { coverageToken: string; partialUpdateConfirmed: boolean }) => api.post<ReadyPublishResult>(`${root}/imports/${batchId}/publish-ready`, { selections, note, ...coverage }, key).then(result=>withPriceDisplay(result,()=>{if(result.publishedCount>0)notifyLogisticsPriceChange('published',result.published.map(v=>v.versionId).sort().join(','))})),
  recompare: (v: Version) => api.post<Version>(`${root}/channels/${v.channelId}/versions/${v.id}/recompare`),
  rollback: (v: Version, note: string) => api.post<Version>(`/logistics/channels/${v.channelId}/versions/${v.id}/rollback`, { note }, idempotencyKey('rollback')).then(result=>withPriceDisplay(result,()=>{if(result.status==='published')notifyLogisticsPriceChange('rollback',result.id)})),
  backup: (id: string) => api.post<{ sha256: string }>(`${root}/datasets/${id}/backup`),
  preview: (id: string, mappings: Mapping[] = []) => api.post<Cutover>(`${root}/datasets/${id}/preview`, { mappings: mappings.map(({ oldChannelId, newChannelId }) => ({ oldChannelId, newChannelId })) }),
  activate: (id: string, preview: Cutover, note: string, unavailableConfirmed: boolean, key: string) => api.post<Cutover>(`${root}/datasets/${id}/activate`, { previewToken: preview.previewToken, mappings: preview.mappings.map(({ oldChannelId, newChannelId }) => ({ oldChannelId, newChannelId })), note, reviewConfirmed: true, unavailableConfirmed }, key).then(result=>withPriceDisplay(result,()=>{notifyLogisticsPriceChange('activated',key)})),
  exportPrices: (id: string, filters: URLSearchParams) => downloadFile(new URLSearchParams({ ...Object.fromEntries(filters), kind: 'prices', id })),
  exportAllChannels: (id: string) => downloadFile(new URLSearchParams({ kind: 'all-channel-prices', id })),
  exportDiff: (v: Version) => downloadFile(new URLSearchParams({ kind: 'version-diff', id: v.id })),
  exportBatchDiff: (id: string) => downloadFile(new URLSearchParams({ kind: 'batch-diff', id })),
  exportVersionStandardized: (v: Version) => downloadFile(new URLSearchParams({ kind: 'version-standardized', id: v.id })),
  exportBatchStandardized: (id: string) => downloadFile(new URLSearchParams({ kind: 'batch-standardized', id })),
  original: (id: string, index: number) => downloadFile(new URLSearchParams({ kind: 'source', id, index: String(index) })),
  evidence: (id: string, index: number) => downloadFile(new URLSearchParams({ kind: 'evidence', id, index: String(index) })),
}

export function logisticsUploadError(files: ArrayLike<Pick<File, 'name' | 'size'>>) {
  const selected = Array.from(files)
  if (!selected.length || selected.length > LOGISTICS_MAX_FILES) return `每批请选择1至${LOGISTICS_MAX_FILES}个文件`
  if (selected.some(file => file.size <= 0 || !/\.xlsx?$/i.test(file.name))) return '只支持非空的 .xls / .xlsx 文件'
  if (selected.some(file => file.size > LOGISTICS_MAX_FILE_BYTES)) return '单个物流文件不能超过100MB'
  if (selected.reduce((total, file) => total + file.size, 0) > LOGISTICS_MAX_BATCH_BYTES) return '同一批次文件总大小不能超过500MB'
  return ''
}

export function formatTransferBytes(value: number) {
  if (!Number.isFinite(value) || value <= 0) return '0 B'
  if (value < 1024) return `${Math.round(value)} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`
  if (value < 1024 * 1024 * 1024) return `${(value / 1024 / 1024).toFixed(1)} MB`
  return `${(value / 1024 / 1024 / 1024).toFixed(2)} GB`
}

export function weightLabel(price: Price) {
  return `${price.weightFromInclusive ? '[' : '('}${Number((price.weightFromKg * 1000).toFixed(3))}, ${Number((price.weightToKg * 1000).toFixed(3))}${price.weightToInclusive === false ? ')' : ']'} g`
}
export function filteredImportFileOutcome(report: ImportFileReport) {
  if (report.status === 'match-pending') return {
    kind: 'ambiguous' as const,
    message: '渠道归属待确认，不能视为价格已全部更新。请核对渠道名称、产品代码及下方匹配报告；已生成的价格草稿仍需审核。',
  }
  if (report.status !== 'filtered') return null
  const sheets = report.sheets || []
  const matches = sheets.flatMap(sheet => sheet.channelMatches || [])
  if (matches.some(match => match.status !== 'matched')) return {
    kind: 'unmatched' as const,
    message: '未匹配到可用的公司渠道，未生成价格草稿、未更新运费。请核对渠道名称、产品代码及下方过滤原因。',
  }
  const filteredSheets = sheets.filter(sheet => sheet.status === 'filtered')
  if (filteredSheets.length && filteredSheets.every(sheet => sheet.filteredFirstNextRows?.length && !sheet.filteredOtherRows?.length)) return {
    kind: 'first-next' as const,
    message: '首重续重价格已过滤，未生成价格草稿、未更新运费。',
  }
  return { kind: 'other' as const, message: '文件已过滤，未生成价格草稿、未更新运费。请查看原始文件与解析证据中的过滤原因。' }
}
export function completedBatchStage(batch: Pick<Batch, 'status' | 'payload'>) {
  if (batch.status !== 'completed') return ''
  if (batch.payload.fileReports?.some(f => ['failed', 'template-pending', 'interrupted'].includes(f.status) || f.sheets?.some(sheet => sheet.templateStatus === 'adapter-required'))) return '存在文件解析失败或新模板待适配，请核对'
  const filtered = (batch.payload.fileReports || []).map(filteredImportFileOutcome).filter(outcome => outcome !== null)
  if (filtered.some(outcome => outcome.kind === 'ambiguous')) return '存在文件渠道归属待确认，请核对'
  if (filtered.some(outcome => outcome.kind === 'unmatched')) return '存在文件未匹配到可用的公司渠道，请核对'
  if (batch.payload.fileReports?.length && filtered.length === batch.payload.fileReports.length) return filtered.every(outcome => outcome.kind === 'first-next') ? '首重续重已过滤，无需审核' : '文件已过滤，未生成价格草稿、未更新运费'
  if (!batch.payload.results.length) return '未生成渠道价格草稿，请核对解析结果'
  if (batch.payload.results.some(r => r.status === 'blocked')) return '存在阻断，请核对'
  if (batch.payload.results.some(r => r.status === 'draft')) return '待审核'
  return '无需审核'
}

export function batchComparisonSummary(result: BatchResult) {
  if (!result.summary) return `${Number(result.priceRows || 0)} 条价格已解析；尚未完成与正式版本的对比，请先处理失败原因`
  const summary = result.summary || {}
  const added = Number(summary.added || 0), removed = Number(summary.removed || 0)
  const rows = Number(result.priceRows ?? added)
  if (result.basePublishedVersionId === '') return `初次导入 ${rows} 条价格；当前渠道没有旧价格版本可比较`
  if (added > 0 && added === removed && !Number(summary.price || 0) && !Number(summary.rule || 0) && !Number(summary.range || 0)) {
    return `新表 ${added} 条与旧表 ${removed} 条没有匹配上；请先核对国家、分区和重量档位，不要直接发布`
  }
  return `${rows} 条价格已解析；下方数字表示相对当前正式版本的变化`
}
const diffKindOrder: DiffKind[] = ['range', 'price', 'rule', 'added', 'removed', 'unchanged']
export function diffKinds(diff: Diff): DiffKind[] {
  const supplied = Array.isArray(diff.kinds) ? diff.kinds.filter(kind => diffKindOrder.includes(kind)) : []
  if (supplied.length) return diffKindOrder.filter(kind => supplied.includes(kind))
  return diffKindOrder.includes(diff.type as DiffKind) ? [diff.type as DiffKind] : []
}
export function aggregateChangeSummary(items: Array<{ summary?: Record<string, number> }>) {
  return items.reduce((total, item) => {
    for (const key of ['added', 'price', 'rule', 'range', 'removed'] as const) total[key] += Number(item.summary?.[key] || 0)
    total.coverageReduced += Number(item.summary?.coverageReduced || 0)
    return total
  }, { added: 0, price: 0, rule: 0, range: 0, removed: 0, coverageReduced: 0 })
}
export function rangeImpact(diff: Diff) {
  const before = diff.previous, after = diff.row
  if (!before) return '重量区间边界调整'
  const fromDelta = Number(after.weightFromKg) - Number(before.weightFromKg)
  const toDelta = Number(after.weightToKg) - Number(before.weightToKg)
  if (fromDelta <= 0 && toDelta >= 0 && (fromDelta < 0 || toDelta > 0)) return '覆盖范围扩大'
  if (fromDelta >= 0 && toDelta <= 0 && (fromDelta > 0 || toDelta < 0)) return '覆盖范围缩小'
  if (fromDelta > 0 && toDelta > 0) return '重量区间整体上移'
  if (fromDelta < 0 && toDelta < 0) return '重量区间整体下移'
  return '重量区间边界调整'
}
export function changeImpact(change: DiffChange, currency = 'CNY') {
  if (change.kind !== 'price' && !change.price) return change.kind === 'range' ? '重量边界变化' : '需复核计费规则'
  if (typeof change.delta !== 'number' || !Number.isFinite(change.delta)) return '价格已变化'
  const amount = `${change.delta > 0 ? '+' : ''}${change.delta.toFixed(2)}`
  const percent = typeof change.percentChange === 'number' && Number.isFinite(change.percentChange) ? ` · ${change.percentChange > 0 ? '+' : ''}${change.percentChange.toFixed(2)}%` : ''
  return `${currency} ${amount}${percent}`
}
export function money(value: unknown) { return typeof value === 'number' && Number.isFinite(value) ? value.toFixed(2) : '—' }
export function shown(value: unknown) { return value == null ? '—' : typeof value === 'object' ? JSON.stringify(value) : String(value) }

import type { Batch, ImportFileReport } from './logisticsRebuild'

type SourceFile = Batch['payload']['files'][number]

export function importSourceAvailable(file: SourceFile, report?: ImportFileReport) {
  const deadline = report?.retentionUntil || file.retentionUntil
  return !file.deletedAt && !['deleted', 'delete-pending'].includes(file.lifecycleStatus || '')
    && (!deadline || Date.parse(deadline) > Date.now())
}

export function importFileProblems(batch: Batch | null) {
  if (!batch || !['failed', 'interrupted', 'completed'].includes(batch.status)) return []
  const { files, fileReports = [], error } = batch.payload
  const stopped = batch.status === 'failed' || batch.status === 'interrupted'
  return files.flatMap((file, index) => {
    const report = fileReports[index]
    const sheets = report?.sheets?.filter(sheet => sheet.templateStatus === 'adapter-required') || []
    const pending = report?.status === 'template-pending' || sheets.length > 0
    const failed = report?.status === 'failed'
    // A batch may also stop during staging, after all worksheet reports were saved.
    const stagingStopped = stopped && error && report?.status === 'parsed' && !file.deletedAt && file.lifecycleStatus !== 'deleted'
    const interrupted = report?.status === 'interrupted' || (!report && stopped) || stagingStopped
    if (!pending && !failed && !interrupted) return []
    const available = importSourceAvailable(file, report)
    const details = sheets.map(sheet => ({
      name: sheet.name, location: sheet.errorLocation && !sheet.message?.includes(sheet.errorLocation) ? sheet.errorLocation : '',
      reason: sheet.message || '未能识别这张工作表的价格结构。', action: sheet.errorAction,
    }))
    const needsUploadHint = !details.length || details.some(sheet => !sheet.action?.includes('上传'))
    const fallback = pending ? '工作表的价格结构需要适配。' : failed ? '文件未能解析，请核对原表格式。' : '文件处理未完成。'
    return [{
      index,
      name: report?.originalFileName || file.originalName || report?.fileName || file.name,
      label: pending ? (report?.sheets?.some(sheet => Number(sheet.priceRows) > 0) ? '部分工作表待适配' : '工作表待适配')
        : failed ? '解析失败' : '处理未完成',
      details,
      reason: report?.message || (!details.length ? error || fallback : ''),
      location: report?.errorLocation,
      action: !available ? '原文件已过期或已清理，请重新上传。'
        : pending ? (needsUploadHint ? '请在修正原表或完成模板适配后重新上传。' : '')
        : report?.errorAction || '如已修改原表，请重新上传。',
      retryable: !pending && available,
    }]
  })
}

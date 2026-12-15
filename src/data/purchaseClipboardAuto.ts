import { parsePurchaseHtmlGrid, readUnifiedPurchaseClipboardResult } from './purchaseClipboard'
import { PURCHASE_PASTE_COLUMNS, UNIFIED_PURCHASE_PASTE_COLUMNS, SPECIAL_PURCHASE_PASTE_COLUMNS, SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS, PURCHASE_PASTE_LIMIT, parsePurchaseClipboard, validatePurchasePaste, type PurchasePasteColumns } from './purchasePaste'

const layoutMessage = '无法唯一识别这段数据的列序，请连同表头复制一次；本次未写入。'
const imageOrBlank = (value: string) => !value.trim() || /^(?:\[?图片\]?|\[?image\]?|=?_?xlfn\.DISPIMG\([\s\S]*\)|=?DISPIMG\([\s\S]*\))$/i.test(value.trim())
const trimSuffix = (row: string[]) => {
  const copy = [...row]
  while (copy.length && !copy[copy.length - 1]!.trim()) copy.pop()
  return copy
}

// The last three blank cells distinguish the full 42-column sheet from the
// old 39-column sheet, where the same positions mean auditNotes/similarSource.
const fullLayout = SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS
const sourceIndex = (field: string) => 3 + fullLayout.findIndex(c => c[1] === field)
const skuIndex = sourceIndex('sku')
const categoryIndex = sourceIndex('category')
const linkIndex = sourceIndex('sourceLink1')

function offerUrl(value: string, cell?: HTMLTableCellElement) {
  const anchors = cell?.querySelectorAll('a')
  let url = value.trim()
  if (anchors?.length) {
    const anchor = anchors[0]!
    if (anchors.length !== 1 || anchor.textContent?.trim() !== url) return
    url = anchor.getAttribute('href')?.trim() || ''
  }
  // Do not forward Shimo's temporary access token or tracking parameters.
  const id = /^https?:\/\/detail\.1688\.com\/offer\/(\d+)\.html(?:[?#][\s\S]*)?$/i.exec(url)?.[1]
  if (id) return 'https://detail.1688.com/offer/' + id + '.html'
}

function sparseOffer(row: string[], width: number, tr?: HTMLTableRowElement) {
  if (width < fullLayout.length + 3 || row.length !== linkIndex + 1 || !row.slice(0, 3).every(imageOrBlank)) return
  if (row.some((value, i) => i >= 3 && value.trim() && ![skuIndex, categoryIndex, linkIndex].includes(i))) return
  const sku = row[skuIndex]!.trim()
  const category = row[categoryIndex]!.trim()
  if (!sku || !category || !/[\p{L}]/u.test(category) || /[\r\n:：]/.test(category)) return
  const sourceLink1 = offerUrl(row[linkIndex]!, tr?.cells[linkIndex])
  if (!sourceLink1) return
  return { sku, category, sourceLink1 }
}

/** Recognize standard layouts only when every nonblank field has one meaning.
 * Never choose a layout by price magnitude, selected account, or a saved default. */
export function readAutoPurchaseClipboardResult(data: Pick<DataTransfer, 'getData'>, startColumn: number, columns: PurchasePasteColumns) {
  const html = parsePurchaseHtmlGrid(data.getData('text/html'), PURCHASE_PASTE_LIMIT + 1, fullLayout.length + 4, true)
  const source = html?.rows ?? parsePurchaseClipboard(data.getData('text/plain'))
  const hasHeader = source[0]?.some(value => value.normalize('NFKC').replace(/[\s*]/g, '').toLowerCase() === 'sku')
  if (hasHeader) {
    // Rectangularize only the empty suffix, including omitted trailing links.
    const width = Math.max(...source.map(row => trimSuffix(row).length))
    const rows = source.map(row => Array.from({ length: width }, (_, i) => row[i] || ''))
    const text = rows.map(row => row.map(value => `"${value.replace(/"/g, '""')}"`).join('\t')).join('\r\n')
    return readUnifiedPurchaseClipboardResult({ getData: type => type === 'text/plain' ? text : '' }, startColumn, { columns, sourceColumns: columns })
  }
  const rows = source.map(trimSuffix)
  while (rows.length && !rows[rows.length - 1]!.length) rows.pop()
  if (rows.length > PURCHASE_PASTE_LIMIT) throw new Error('每次最多100行，请分批粘贴')
  if (!rows.some(row => row.length)) return { rows: [], skippedImageColumns: false }
  if (startColumn > 0) {
    if (rows.some(row => row.length + startColumn > columns.length)) throw new Error('整行复制请从“报价日期”列粘贴；本次未写入')
    return { rows, skippedImageColumns: false }
  }
  const offers = rows.map((row, i) => {
    const tr = html?.sourceRows[i]
    return sparseOffer(row, tr?.cells.length ?? source[i]!.length, tr)
  })
  if (offers.some(Boolean)) {
    // In a mixed selection keep the ordinary layout checks for every price.
    offers.forEach((offer, i) => { if (offer) rows[i]![linkIndex] = offer.sourceLink1 })
    if (offers.every((offer, i) => offer || !rows[i]!.length)) {
      const mapped = offers.map(offer => columns.map(([, field]) =>
        offer && (field === 'sku' || field === 'category' || field === 'sourceLink1') ? offer[field] : ''))
      if (mapped.some(row => validatePurchasePaste([row], true, columns).issues.length)) throw new Error(layoutMessage)
      return { rows: mapped, skippedImageColumns: true, sparseOffers: true }
    }
  }
  const results = new Map<string, { rows: string[][]; skippedImageColumns: boolean }>()
  const layouts = [PURCHASE_PASTE_COLUMNS, SPECIAL_PURCHASE_PASTE_COLUMNS, UNIFIED_PURCHASE_PASTE_COLUMNS, SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS]
    .filter(layout => layout.every(([, field]) => columns.some(c => c[1] === field)))
  for (const offset of [0, 3]) {
    if (offset && !rows.every(row => !row.length || (row.length >= 7 && row.slice(0, 3).every(imageOrBlank)))) continue
    const cells = rows.map(row => row.slice(offset))
    for (const layout of layouts) {
      if (cells.some(row => row.length > layout.length)) continue
      const mapped = cells.map(row => columns.map(([, field]) => row[layout.findIndex(c => c[1] === field)] || ''))
      // Validate each row separately: duplicate SKUs must not hide a malformed row.
      if (mapped.some(row => row.some(value => value.trim()) && validatePurchasePaste([row], true, columns).issues.length)) continue
      // Free-shipping inference is not layout evidence: inspect the source flag.
      // Link columns also anchor the suffix so stock/factory/category cannot be
      // silently accepted as links after choosing the wrong invoice layout.
      if (mapped.some(row => columns.some(([, field], i) => {
        const value = row[i]!.trim()
        if (!value) return false
        if (field === 'freeShipping') return !['是', '否'].includes(value)
        if (field === 'invoiceType' || field === 'specialInvoiceType') return /^\d+(?:\.\d+)?[%％]?$/.test(value)
        if (/^sourceLink[123]$/.test(field) || field === 'similarSource') return !/^(?:https?:\/\/|www\.)\S+$/i.test(value)
        return false
      }))) continue
      results.set(JSON.stringify(mapped), { rows: mapped, skippedImageColumns: offset === 3 })
    }
  }
  if (results.size !== 1) throw new Error(layoutMessage)
  const result = [...results.values()][0]!
  const linkColumn = columns.findIndex(c => c[1] === 'sourceLink1')
  if (offers.some((offer, i) => offer && result.rows[i]![linkColumn] !== offer.sourceLink1)) throw new Error(layoutMessage)
  return result
}

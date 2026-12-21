import { request, type RequestTrace } from './http'
import type { PurchasePastePatch } from '@/data/purchasePaste'
import type { PurchaseProductRecord } from '@/data/purchaseStore'

export interface PasteExpected { sku: string; productId: string | null; version: number | null; updatedAt: string | null }
export interface PasteSkipped { sku: string; sourceRow: number }
export interface PastePreviewRow {
  sourceRow: number
  sku: string
  action: 'create' | 'update' | 'unchanged'
  expected: PasteExpected
  changes: { field: string; label: string; before: unknown; after: unknown }[]
  notices: string[]
  effective: Partial<PurchaseProductRecord>
}
export interface PastePreview { rows: PastePreviewRow[]; skipped: PasteSkipped[] }
export interface PasteResult { added: PurchaseProductRecord[]; updated: PurchaseProductRecord[]; unchanged: string[]; skipped: PasteSkipped[] }
export interface PasteSavedCounts { added: number; updated: number; unchanged: number; skipped: number }
export const previewPurchasePaste = (rows: PurchasePastePatch[], unified: boolean | undefined, signal: AbortSignal, trace: RequestTrace) =>
  request<PastePreview>(`/purchase-products/paste/${unified ? 'shared/' : ''}preview`, { method: 'POST', body: JSON.stringify(rows), signal }, trace)
export const confirmPurchasePaste = (rows: PurchasePastePatch[], expected: PasteExpected[], unified = false) =>
  request<PasteResult>(`/purchase-products/paste/${unified ? 'shared/' : ''}confirm`, { method: 'POST', body: JSON.stringify({ rows, expected }), signal: AbortSignal.timeout(60_000) })

<script setup lang="ts">
import { batchItemLabel } from '@/services/batchSingleQuotation'
import type { ShippingBatchEntry } from '@/services/batchShippingInput'
import { isBundleQuotation, isSingleQuotation } from '@/data/quotationModes'

import { loadWomensPricing, womensPricingSample, womensPolicyLabel, WOMENS_PRICING_UNAVAILABLE, WOMENS_PRICING_UPDATED, type WomensPricingSample } from '@/data/womensPricing'
import { appUpdate } from '@/services/appUpdate'
import { quotationRecoveryState, quotationRecoveryScope, registerQuotationUpdateRecovery, readQuotationUpdateRecovery, clearQuotationUpdateRecovery } from '@/services/quotationUpdateRecovery'
import type { QuoteSheetRecovery } from '@/services/quoteSheetRecovery'
import { checkFobFinanceVersion } from '@/services/fobFinanceFreshness'
import { refreshReviewNotifications } from '@/data/reviewNotifications'
import { getDomesticFreightWarning } from '@/domain/domesticFreightWarning'
import { legacyPurchaseDisplay } from '@/services/legacyPurchaseDisplay'
import { canViewFullPricing, canViewLogisticsCost } from '@/data/quotationVisibility'
import { quotationInputMode, quotationModeForCustomer, isWomensQuotation, isManualQuotation, normalizeQuotationMode, quotationModeLabels, manualDecimal, manualPricingInput, manualQuantity } from '@/data/quotationModes'
import { normalizeShippingNote, shippingQuotationSummary, SHIPPING_NOTE_MAX_LENGTH, SHIPPING_NOTE_LENGTH_ERROR } from '@/data/shippingQuotationNote'
import ManualQuotePanel from '@/components/quotation/ManualQuotePanel.vue'
import ShippingEntrySwitch from '@/components/quotation/ShippingEntrySwitch.vue'
import QuotationFeatureBoundary from '@/components/quotation/QuotationFeatureBoundary.vue'
import { validateFobDiscount, FOB_DISCOUNT_ERROR } from '@/services/fobQuotation'
import FobQuotePanel from '@/components/quotation/FobQuotePanel.vue'
import { FOB_SMALL_ORDER_POLICY } from '@/services/fobQuotation'
import { canUseFob } from '@/data/fobAccess'
import { captureQuoteRowOrder } from '@/data/quoteSheetRowOrder'
import { mapAveragePlans } from '@/data/quoteChannelAverage'
import "@/styles/quotationCompact.css"
import { loadCustomerOperationSettings, resolveCustomerOperation, customerOperationFeeForQuantity, addCustomerOperationFee, CUSTOMER_OPERATION_FEES_UPDATED } from '@/data/customerOperationFees'
import { purchaseCategoryForSkus } from '@/data/quotationAnalytics'
import { customerGradeLabel, financeAuthorizedChannelKeys, financeIsraelDeliveryModes } from '@/data/financeChannelPolicies'
import { quoteSheetBundleSkus, quoteSheetRowKey } from '@/data/customerQuoteSheet'
import { displayWeightGrams, sumDecimal, productDecimal } from "@/services/quotationDecimal"
import { quotationRowsSignature as matrixRowsSignature } from '@/services/quotationRowsSignature'
import { normalizeLogisticsAttribute, quotationLogisticsAttribute, quotationLogisticsAttributeOptions } from '@/data/logisticsAttributes'
import { quoteCnyFromUsd } from '@/services/quotationMoney'
import { calculateFinanceQuoteFees, FINANCE_SURCHARGE_SETTINGS_UPDATED_EVENT, loadFinanceSurchargeSettings } from '@/data/financeSurchargeSettings'
import { defineAsyncComponent, computed, shallowRef, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch, watchEffect } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { loadRecord } from '@/data/quotationRecordQuery'
import { quotationReissuePayload } from '@/services/quotationReissue'
import { currentAuthUser } from '@/data/authStore'
import { loadLastQuotationCustomer, rememberQuotationCustomer, type LastQuotationCustomer } from '@/data/lastQuotationCustomer'
import { createCountryQuotationCache } from '@/services/countryQuotationCache'
import { createCountryQuotationGeneration } from '@/services/countryQuotationGeneration'
import { loadAdditionalCountryRules } from '@/services/publishedLogisticsCountryLoader'
import { changedFinanceSettings, financeSettingVersions, financeSettingsAreHydrated, financeSettingsAreLoading, financeSettingsLoadError, hydrateFinanceSettings, readFinanceSetting, type FinanceSettingVersions } from '@/services/financeSettings'
import { checkSelectedLogistics, loadQuotationSync, purchaseRevision, quotationPollingSkus, startQuotationSync } from '@/services/quotationSync'
import { ApiError } from '@/services/http'
import { buildQuotationWeightSnapshot, parseSpecialPackagingGrams, SPECIAL_PACKAGING_ERROR } from '@/data/quotationWeightSnapshot'
import { draftSelection, migrateDraftMatrix, loadQuotationDraft, saveQuotationDraft, type DraftChannelSelection, type QuotationDraftPayload } from '@/services/quotationDrafts'
import { applyCommissionThreshold, parseCommissionThreshold, COMMISSION_THRESHOLD_ERROR } from '@/services/quotationCommission'
import { validateQuotationConditions } from '@/services/quotationValidation'
import { purchaseInvoicePending, PURCHASE_INVOICE_PENDING_MESSAGE } from '@/services/purchaseInvoiceConfirmation'
import { logisticsRebuilding, buildQuoteLogisticsCountryQuery, loadPublishedLogisticsManifest, loadPublishedLogisticsRules, loadPublishedLogisticsRuleCatalog } from '@/data/publishedLogisticsRepository'
import { loadQuotationWorkspaceConfiguration } from '@/services/quotationWorkspaceBootstrap'
import { loadQuotationReadiness, type QuotationReadiness } from '@/services/quotationReadiness'
import QuotationHeader from '@/components/quotation/QuotationHeader.vue'
import QuotationCondition from '@/components/quotation/QuotationCondition.vue'
import ProductInfoCard from '@/components/quotation/ProductInfoCard.vue'
import BundleProductCard from '@/components/quotation/BundleProductCard.vue'
import CostWeightPanel from '@/components/quotation/CostWeightPanel.vue'
import QuotationPreviewSave from '@/components/quotation/QuotationPreviewSave.vue'
import type { QuoteSheetSourceRow } from '@/data/customerQuoteSheet'
import QuotationCommonMatrix from '@/components/quotation/QuotationCommonMatrix.vue'
import QuotationTemplateMatrix from '@/components/quotation/QuotationTemplateMatrix.vue'
import { type BundleQuoteItem, type QuotationCountrySummary, type QuotationMatrixRow, type QuotationComparisonCopy, type QuotationMode, type QuotationPresetSelection, type QuotationProduct as Product } from '@/components/quotation/types'
import { type LogisticsRule, logisticsUnavailableReason, isAustraliaQuoteCountry, sameQuotationRegion, billingQuoteRegion, calculateLogisticsFee, formatLogisticsEta, findPriceRow, logisticsCountries, logisticsQuoteRegions, logisticsRuleForChannel, logisticsRules, replaceLogisticsRules } from '@/data/logistics'
import { findPurchaseProduct, loadPurchaseProduct, purchaseDisplayName, purchaseQuoteBlockingMessage, purchaseQuoteFreightUnit, purchaseQuoteFreightLabel, type PurchaseProductRecord } from '@/data/purchaseStore'
import { createQuotationRecord, quotationSubmitter } from '@/data/quotationRecords'
import { cancelQuotation, withdrawalSubmitter } from '@/services/quotationWithdrawal'
import type { QuotationDraftState } from '@/services/quotationDrafts'
import { preferredQuotationImage } from '@/data/quotationImages'
import { FINANCE_TAX_SETTINGS_UPDATED_EVENT, loadFinanceTaxSettings } from '@/data/financeTaxSettings'
import { inferCountryContinent } from '@/data/countryClassification'
import {
  customerGradeCoefficient,
  countriesAvailableForCategory,
  FINANCE_COUNTRY_SETTINGS_UPDATED_EVENT,
  financeAllowsLogisticsChannel,
  financeAllowedChannelKeys,
  financeChannelKey,
  financeCountryOptionsForCategory,
  loadFinanceExchangeRate,
  loadCustomerGradeSettings,
  loadFinanceChannelPolicies,
  loadFinanceCountrySettings,
  saveFinanceCountrySettings,
  type CustomerGrade,
} from '@/data/financeChannelPolicies'
import {
  bundleBaseWeight as calculateBundleBaseWeight,
  bundleDomesticFreight as calculateBundleDomesticFreight,
  bundleGoodsWeight as calculateBundleGoodsWeight,
  bundlePackagingWeight as calculateBundlePackagingWeight,
  bundlePurchaseCost as calculateBundlePurchaseCost,
  hasQuotationProduct,
  purchaseQuotationIssues,
  monthlySalesTierLabel as calculateMonthlySalesTierLabel,
  normalizedQuoteQuantity,
  normalizePurchaseTier,
  purchasePriceBreakdown as calculatePurchasePriceBreakdown,
  purchasePriceForMonthlySales as calculatePurchasePriceForMonthlySales,
  singleActualWeight as calculateSingleActualWeight,
  singleBaseWeight as calculateSingleBaseWeight,
  singlePackagingWeight as calculateSinglePackagingWeight,
  usdPriceFromCny as convertCnyToUsd,
} from '@/services/quotationCalculator'

// Batch workspace reuses the proven calculator, but never enters ordinary persistence.
const FobCorrectionDialog = defineAsyncComponent(() => import('@/components/quotation/FobCorrectionDialog.vue'))

const props = defineProps<{ resumeQuoteId?: string; batchCapture?: boolean; batchShipping?: boolean; beforeShippingQuery?: () => Promise<boolean>; shippingEntries?: ShippingBatchEntry[]; batchInitialSku?: string; batchSize?: number; batchSkus?: string[] }>()
const emit = defineEmits<{ batchCaptured: [value: import('@/services/batchSingleQuotation').BatchSingleItem]; batchPreparing: [value: boolean]; batchSampleBusy: [value: boolean] }>()
let batchCalculationActive = false
let batchCaptured: import('@/services/batchSingleQuotation').BatchSingleItem | undefined
const batchQuantities = ref<number[]>()
const batchShippingRevision = ref(0)
const batchReady = ref(false)
const batchSampleSku = ref('')
const batchSampleSwitching = ref(false)
const batchSampleError = ref('')
let batchReturnConditions: QuotationDraftPayload | undefined
const batchSampleBlock = computed(() => !props.batchCapture || batchCalculationActive ? '' : batchSampleSwitching.value ? '正在切换样例，请稍候' : batchSampleError.value || (!props.batchSkus?.length ? '请先勾选需要报价的 SKU' : props.batchSkus.includes(batchSampleSku.value) ? '' : '当前样例未选入，请选择一个已勾选的 SKU'))
const displayGrams = displayWeightGrams
function ruleSupportsShipment(rule: (typeof logisticsRules)[number], country: string, weightKg: number, logisticsAttribute: string) {
  return rule.status === '启用' && Boolean(findPriceRow(rule, country, weightKg, [logisticsAttribute], quoteRegionForCountry(country)))
}
function channelsForShipment(logisticsAttribute: string, country: string, weightKg: number) {
  return [...new Set(logisticsRules
    .filter(rule => ruleSupportsShipment(rule, country, weightKg, logisticsAttribute))
    .flatMap(rule => rule.relations
      .filter(relation => financeAllowsLogisticsChannel(financePolicies.value, logisticsAttribute, country, rule.id, relation))
      .map(relation => relation.carrier)))]
}
function rulesForShipment(logisticsAttribute: string, carrier: string, country: string, weightKg: number) {
  return logisticsRules
    .filter(rule => ruleSupportsShipment(rule, country, weightKg, logisticsAttribute)
      && rule.relations.some(relation => relation.carrier === carrier && financeAllowsLogisticsChannel(financePolicies.value, logisticsAttribute, country, rule.id, relation)))
    .map(rule => rule.name)
}
const currentSalespersonName = computed(() => currentAuthUser.value.name)
const currentSalespersonAccount = computed(() => currentAuthUser.value.account || '—')
const selectedSalesperson = computed(() => currentSalespersonAccount.value === '—'
  ? currentSalespersonName.value
  : `${currentSalespersonName.value}（${currentSalespersonAccount.value}）`)
const customerGradeSettings = reactive(loadCustomerGradeSettings())
const womensPricing = ref(loadWomensPricing())
const womensPricingBlock = computed(() => isWomensQuotation(quoteMode.value) && !womensPricing.value?.enabled ? WOMENS_PRICING_UNAVAILABLE : '')
const selectedCustomerGrade = ref<CustomerGrade>('S')
const financeExchangeRate = loadFinanceExchangeRate()
const exchange = ref({ usd: financeExchangeRate.usdCny, eurUsd: financeExchangeRate.eurUsd, updatedAt: financeExchangeRate.updatedAt })
const notice = ref('')
const readiness = ref<QuotationReadiness | null>(null)
const logisticsLoadState = ref<'idle' | 'loading' | 'ready' | 'stale' | 'empty' | 'error'>('idle')
const logisticsLoadError = ref('')
const logisticsRevision = ref('')
// The published rules live in a shared, non-reactive array. The manifest revision can
// stay unchanged across reloads, so keep a local generation to invalidate matrices
// whenever that array is cleared or repopulated.
const logisticsRulesGeneration = ref(0)
const countryRulesGeneration = createCountryQuotationGeneration(logisticsRulesGeneration)
const savingQuotation = ref(false)
const syncPending = ref('')
const syncError = ref('')
const syncRefreshing = ref(false)
const productQueryBusy = ref(false)
const purchaseQueryError = ref('')
let stopLiveSync: (() => void) | undefined
let viewDisposed = false
let productQueryGeneration = 0
let productQueryAbort: AbortController | null = null
const bundleQueryGenerations = new WeakMap<BundleQuoteItem, number>()
let logisticsRequest: AbortController | null = null
const showRule = ref(false)
const showHistory = ref(false)
const customQuoteQuantity = ref(3)
const selectedQuoteRegions = ref<Record<string, string>>({})
const templateQuoteRows = ref<QuotationMatrixRow[]>([])
const commonQuoteRows = ref<QuotationMatrixRow[]>([])
// Keep draft identities independently of whether a hidden matrix has calculated prices.
const modeSelections = ref<Record<'common' | 'template', DraftChannelSelection[]>>({ common: [], template: [] })
const activeTemplateSnapshot = ref<{ id: string; name: string } | null>(null)
const quoteMatrixMode = ref<'common' | 'template'>('template')
const templateSelectionState = ref<'loading' | 'ready' | 'error'>('ready')
const commonSelectionState = ref<'loading' | 'ready' | 'error'>('ready')
const templateSaveBlockReason = computed(() => quoteMatrixMode.value !== 'template' || templateSelectionState.value === 'ready' ? ''
  : templateSelectionState.value === 'loading' ? '模板渠道正在加载，请稍候' : '模板渠道加载失败，请先重试加载')
const commonMatrix = ref<InstanceType<typeof QuotationCommonMatrix> | null>(null)
const templateWorkbench = ref<InstanceType<typeof QuotationTemplateMatrix> | null>(null)
function createTemplateFromCurrentMode() {
  const mode = quoteMatrixMode.value
  if (mode === 'template' || !templateWorkbench.value) return
  const rows = commonQuoteRows.value
  if (!rows.length) return
  templateWorkbench.value.startFromSelection(rows, '快速报价清单')
  quoteMatrixMode.value = 'template'
}
const quoteMode = ref<QuotationMode>(props.batchShipping ? 'shipping-only' : 'single')
// FOB is a separate calculation workspace; it never serializes into a channel quotation or its draft.
const fobKey = ref(0)
const fobDiscount = ref('1')
watch(() => currentAuthUser.value.id, () => { fobDiscount.value = '1' })
const fobDiscountError = computed(() => { try { validateFobDiscount(Number(fobDiscount.value)); return '' } catch { return FOB_DISCOUNT_ERROR } })
const fobInitial = ref<{classification?: import('@/services/fobClassification').FobClassification;sku:string;source:'fob'|'standard';customer:string;quantity:number;batch?:{text:string;mode:'tiers'|'quantity';customer:string;sources:('fob'|'standard')[]}}>()
const fobActive = ref(false)
watch(canUseFob, allowed => { if (!allowed) fobActive.value = false })
const fobPanel = ref<InstanceType<typeof FobQuotePanel> | null>(null)
const fobStatus = ref('待查询SKU')
const fobRate = computed(() => financeSettingsAreHydrated() ? Number(readFinanceSetting<{ usdCny?: number }>('exchange-rate')?.usdCny) || 0 : 0)
const fobSmallOrderPolicy = FOB_SMALL_ORDER_POLICY
async function retryFobFinance() {
  try { await hydrateFinanceSettings({ force: true }) }
  catch (e) { toast(e instanceof Error ? e.message : '财务汇率读取失败') }
}
const manualCost = ref('')
const manualWeightGrams = ref('')
const shippingNote = ref('')
const shippingNoteError = computed(() => quoteMode.value === 'shipping-only' && normalizeShippingNote(shippingNote.value).length > SHIPPING_NOTE_MAX_LENGTH ? SHIPPING_NOTE_LENGTH_ERROR : '')
const manualQueried = ref(false)
const manualMode = computed(() => isManualQuotation(quoteMode.value))
const manualPricing = computed(() => manualPricingInput(quoteMode.value, manualCost.value, manualWeightGrams.value))
const manualInputError = computed(() => !manualMode.value || manualPricing.value ? '' : quoteMode.value === 'shipping-only' ? '重量须大于0且不超过1000000克，最多3位小数' : '请填写有效成本（0～1000000元，最多2位小数）和重量（大于0且不超过1000000克，最多3位小数）')
const manualPanelError = ref('')
function invalidateManualQuery() {
  // Batch restoration owns rule-cache invalidation; every weight is still recalculated.
  if (props.batchShipping && batchCalculationActive) return
  if (recoveryRestoring.value) return
  if (!manualMode.value) return
  manualQueried.value = false; manualPanelError.value = ''
  cancelQuoteLogistics()
  const p = products.value[0]
  p.rule = ''; p.channel = ''; p.selectedChannelKey = ''; p.freight = 0; p.status = '条件已变更，请重新查询'
  commonQuoteRows.value = []; templateQuoteRows.value = []
}
watch([manualCost, manualWeightGrams], invalidateManualQuery, { flush: 'sync' })
async function loadBatchShippingChannels() {
  if (props.beforeShippingQuery && !await props.beforeShippingQuery()) return
  await queryManualQuote()
}
async function queryManualQuote() {
  if (!manualMode.value || savingQuotation.value || syncRefreshing.value) return
  if (blockConditionProgress(conditionIssues({ includeSku: false, includeCategory: false }))) return
  if (!manualPricing.value) { manualPanelError.value = manualInputError.value; return }
  manualPanelError.value = ''; manualQueried.value = true; draftNeedsQuery.value = false
  await ensureQuoteLogistics(products.value[0])
}
function quotationHasInputs() {
  return manualMode.value ? manualQueried.value && !!manualPricing.value : hasQuotationProduct(quoteMode.value, products.value[0]?.sku || '', bundleItems.value)
}
const route = useRoute()
const router = useRouter()
const pendingReissue = shallowRef<Awaited<ReturnType<typeof loadRecord>>>(null)
const priorityProcessing = ref(false)
const reissueSource = ref('')
const reissueBusy = ref(false)
const reissueError = ref('')
let reissueHandled = false
function finishReissueRequest() {
  reissueHandled = true
  const query = { ...route.query }
  delete query.reissue
  void router.replace({ query }).catch(() => undefined)
}

async function applyReissue() {
  const record = pendingReissue.value
  if (!record || reissueBusy.value) return
  reissueBusy.value = true
  reissueError.value = ''
  try {
    window.clearTimeout(draftTimer)
    await draftSavePromise
    if (draftSource.value) throw new Error('当前正在编辑撤回报价，请返回我的报价后再次发起')
    if(record.quoteMode==='fob') {
      if(!record.fob || !canUseFob.value)throw new Error('无法载入FOB报价')
      fobDiscount.value=String(record.fob.discount ?? 1)
      fobInitial.value={classification:record.fob.product.classification,sku:record.primarySku,source:record.fob.product.source,customer:record.customerName,quantity:record.fob.quantity}
      if(record.fob.quantities?.length)fobInitial.value.batch={text:record.fob.quantities.map(q=>`${record.primarySku}\t${q}`).join('\n'),mode:'quantity',customer:record.customerName,sources:record.fob.quantities.map(()=>record.fob!.product.source)}
      if(record.fob.schemaVersion===2 && record.fob.items?.length)fobInitial.value.batch={text:record.fob.items.map(item=>`${item.product.sku}\t${item.quantity}`).join('\n'),mode:record.fob.displayMode,customer:record.customerName,sources:record.fob.items.map(item=>item.product.source)}
      fobKey.value++;fobActive.value=true;pendingReissue.value=null;finishReissueRequest();return
    }
    const payload = quotationReissuePayload(record)
    const skus = isManualQuotation(payload.quoteMode) ? [] : isBundleQuotation(payload.quoteMode) ? payload.bundleItems.map(item => item.sku) : [payload.product.sku]
    const purchases = new Map<string, PurchaseProductRecord | undefined>()
    for (const sku of skus) purchases.set(sku.trim().toUpperCase().replace(/\s+/g, ''), await recordForDraftSku(sku))
    await applyDraftPayload(payload, purchases, { restoreQuotation: true })
    draftReady.value = true
    markDraftDirty()
    reissueSource.value = record.no
    pendingReissue.value = null
    finishReissueRequest()
  } catch (error) {
    reissueError.value = error instanceof Error ? error.message : '再次发起失败，请重试'
  } finally { reissueBusy.value = false }
}
function keepExistingDraft() {
  pendingReissue.value = null
  finishReissueRequest()
}
const purchaseRecords = ref<PurchaseProductRecord[]>([])
const missingPurchaseSkus = reactive(new Set<string>())
const financePolicies = shallowRef(loadFinanceChannelPolicies())
const financeCountrySettings = ref(loadFinanceCountrySettings())
const financeSurchargeSettings = ref(loadFinanceSurchargeSettings())
const financeTaxSettings = ref(loadFinanceTaxSettings())
const quotationAttributeOptions = computed(() => {
  const policies = financePolicies.value
  if (!financeSettingsAreHydrated()) return []
  const authorized = new Set(policies.filter(policy => policy.enabled).map(policy => normalizeLogisticsAttribute(policy.category)))
  return quotationLogisticsAttributeOptions([...authorized])
})
let appliedFinanceVersions: FinanceSettingVersions = {}
const skuSearch = ref('')
const customerName = ref('')
const selectedCustomerId = ref('')
const customerOperationSettings = ref(loadCustomerOperationSettings())
const customerOperation = computed(() => resolveCustomerOperation(customerOperationSettings.value, selectedCustomerId.value, customerName.value))
function typeCustomerName(value: string) { selectedCustomerId.value = ''; customerName.value = value }
function selectFinanceCustomer(id: string) {
  const customer = customerOperationSettings.value.customers.find(row => row.id === id && row.enabled)
  if (customer) { selectedCustomerId.value = customer.id; customerName.value = customer.name }
}
const productCategory = computed(() => manualMode.value ? '' : purchaseCategoryForSkus(isBundleQuotation(quoteMode.value) ? bundleItems.value.filter(item => item.sku).map(item => item.sku) : [products.value[0]?.sku || ''], new Map(purchaseRecords.value.map(item => [item.sku.toUpperCase(), item]))))
const monthlySalesEstimate = ref('10')
const specialPackagingGrams = ref('')
const specialPackagingError = computed(() => manualMode.value ? '' : parseSpecialPackagingGrams(specialPackagingGrams.value) === null ? SPECIAL_PACKAGING_ERROR : '')
watch(specialPackagingGrams, () => { if (draftReady.value && !specialPackagingError.value) products.value.forEach(p => normalizeRule(p, true)) })
const specialPackagingWeightKg = computed(() => { if (manualMode.value) return 0; const grams = parseSpecialPackagingGrams(specialPackagingGrams.value); return grams === null ? NaN : productDecimal(grams, 0.001) })
const commissionThreshold = ref('1')
const commissionError = computed(() => parseCommissionThreshold(commissionThreshold.value) == null ? COMMISSION_THRESHOLD_ERROR : '')
const draftSource = ref<QuotationDraftState['sourceQuote']>()
const clearingDraft = ref(false)
const submitWithdrawn = withdrawalSubmitter()
const draftVersion = ref(-1)
const draftUpdatedAt = ref('')
const draftStatus = ref<'loading' | 'idle' | 'dirty' | 'saving' | 'saved' | 'error' | 'conflict'>('loading')
const draftError = ref('')
const draftRestored = ref(false)
const draftNeedsQuery = ref(false)
const draftChannelNotice = ref('')
type UpdateRecovery = { payload: QuotationDraftPayload; sheet?: QuoteSheetRecovery; sourceId?: string; sourceVersion: number; raw: { manualCost: string; manualWeightGrams: string; specialPackagingGrams: string; commissionThreshold: string; skuSearch: string } }
const recoveryNotice = ref('')
const recoveryRestoring = ref(false)
const recoveryPending = ref<UpdateRecovery | null>(null)
let stopUpdateRecovery: (() => void) | undefined
const recoveryScope = () => quotationRecoveryScope(currentAuthUser.value.id, route.fullPath)
async function captureUpdateRecovery(): Promise<UpdateRecovery> {
  if (fobActive.value) throw new Error('当前为FOB报价，请先完成或保留FOB内容再刷新')
  if (!draftReady.value || recoveryRestoring.value || recoveryPending.value || productQueryBusy.value || syncRefreshing.value || savingQuotation.value || draftSavePromise || draftStatus.value === 'conflict') throw new Error('报价正在加载、恢复或保存，请完成当前操作后重试刷新')
  if (document.activeElement instanceof HTMLElement) document.activeElement.blur()
  await nextTick()
  const payload = draftPayload(), signature = draftSignature()
  const sheet = await quotationPreview.value?.captureRecovery()
  if (signature !== draftSignature()) throw new Error('保留期间报价条件已变化，请重试刷新')
  return { payload, sheet, sourceId: draftSource.value?.id, sourceVersion: draftVersion.value,
    raw: { manualCost: manualCost.value, manualWeightGrams: manualWeightGrams.value, specialPackagingGrams: specialPackagingGrams.value, commissionThreshold: commissionThreshold.value, skuSearch: skuSearch.value } }
}
async function restoreUpdateRecovery(snapshot: UpdateRecovery) {
  if (recoveryRestoring.value) return
  recoveryPending.value = snapshot
  recoveryRestoring.value = true
  recoveryNotice.value = '正在恢复更新前的报价内容，并按最新资料核价…'
  const scope = recoveryScope(), previousSignature = lastSavedDraftSignature
  try {
    if (snapshot.payload?.schemaVersion !== 2 || snapshot.sourceId !== draftSource.value?.id || (snapshot.sourceId && snapshot.sourceVersion !== draftVersion.value)) throw new Error('关联报价或服务器草稿已变化，不能自动覆盖；刷新前的备份仍保留')
    await applyDraftPayload(snapshot.payload, undefined, { restoreQuotation: true, preserveInputs: true })
    if (viewDisposed || recoveryScope() !== scope) throw new Error('账号或页面已变化，请返回原报价入口恢复')
    manualCost.value = snapshot.raw.manualCost
    manualWeightGrams.value = snapshot.raw.manualWeightGrams
    specialPackagingGrams.value = snapshot.raw.specialPackagingGrams
    commissionThreshold.value = snapshot.raw.commissionThreshold
    skuSearch.value = snapshot.raw.skuSearch
    await nextTick()
    if (hasQueriedQuotationProduct.value) {
      if (!['ready', 'empty'].includes(logisticsLoadState.value)) throw new Error(logisticsLoadError.value || '最新物流尚未核验，请重试恢复')
      await new Promise<void>((resolve, reject) => {
        let stop: (() => void) | undefined
        const timer = window.setTimeout(() => { stop?.(); reject(new Error('渠道恢复超时，请重试恢复')) }, 30_000)
        const selectionState = () => quoteMatrixMode.value === 'template' ? templateSelectionState.value : commonSelectionState.value
        stop = watch(() => [selectionState(), countryLoads.value, countryLoadError.value] as const, ([state, loading, error]) => {
          if (error || state === 'error') { window.clearTimeout(timer); stop?.(); reject(new Error(error || '渠道恢复失败，请重试恢复')) }
          else if (!loading && state === 'ready') { window.clearTimeout(timer); stop?.(); resolve() }
        }, { flush: 'post' })
        if (!countryLoads.value && selectionState() === 'ready') { window.clearTimeout(timer); stop(); resolve() }
      })
    }
    await nextTick()
    if (snapshot.sheet) {
      if (!quotationPreview.value) throw new Error('报价表格尚未就绪，请重试恢复')
      await quotationPreview.value.restoreRecovery(snapshot.sheet)
    }
    if (viewDisposed || recoveryScope() !== scope) throw new Error('账号或页面已变化，请返回原报价入口恢复')
    const unavailable = savedQuoteRows.value.filter(row => row.available === false)
    if (unavailable.length) draftChannelNotice.value += ` 以下渠道暂不能计价，请核对：${unavailable.map(row => [row.country, row.transport || row.rule, row.availabilityMessage].filter(Boolean).join(' · ')).join('；')}`
    await establishDraftBaseline(draftSource.value ? 'saved' : 'idle')
    lastSavedDraftSignature = previousSignature
    markDraftDirty()
    recoveryPending.value = null
    clearQuotationUpdateRecovery(scope)
    recoveryNotice.value = hasQueriedQuotationProduct.value
      ? '已恢复更新前的报价条件、渠道和表格编辑，并按当前资料重新计算。请核对价格后保存；手填客户价已保留。'
      : '已恢复更新前的报价条件和表格编辑，请查询商品并核对最新价格后保存。'
  } catch (error) {
    recoveryNotice.value = `恢复尚未完成：${error instanceof Error ? error.message : '请重试'}。备份仍保留，不会写入历史报价。`
    draftReady.value = true
  } finally { recoveryRestoring.value = false }
}
const draftReady = ref(false)
const draftInitializationFailed = ref(false)
const showDraftLeaveDialog = ref(false)
const showDraftConflictDialog = ref(false)
const resolvingDraftConflict = ref(false)
const restoredCommonSelections = ref<QuotationPresetSelection[]>([])
const restoredTemplateSelections = ref<QuotationPresetSelection[]>([])
const restoredSelectionVersion = ref(0)
let draftDirty = false
let draftTimer = 0
let draftSavePromise: Promise<void> | null = null
let lastSavedDraftSignature = ''
let leaveDecision: ((allowed: boolean) => void) | null = null
function monthlySalesTierLabel(value = monthlySalesEstimate.value) {
  return calculateMonthlySalesTierLabel(value)
}
function purchasePricingForMonthlySales(record: PurchaseProductRecord, invoiceTaxApplied = true) {
  return calculatePurchasePriceBreakdown(record, monthlySalesEstimate.value, invoiceTaxApplied)
}
function purchasePriceForMonthlySales(record: PurchaseProductRecord, invoiceTaxApplied = true) {
  return calculatePurchasePriceForMonthlySales(record, monthlySalesEstimate.value, invoiceTaxApplied)
}
const initialLogisticsAttribute = quotationAttributeOptions.value[0] || '普货'
const initialCountry = financeCountryOptionsForCategory(financePolicies.value, initialLogisticsAttribute, financeCountrySettings.value)[0]?.name || ''
const initialWeight = 0.001
const initialChannel = channelsForShipment(initialLogisticsAttribute, initialCountry, initialWeight)[0] || ''
const initialRule = rulesForShipment(initialLogisticsAttribute, initialChannel, initialCountry, initialWeight)[0] || ''

function quoteRegionForCountry(country: string) {
  const regions = logisticsQuoteRegions(country)
  return regions.length ? (selectedQuoteRegions.value[country] || '') : ''
}
function changeQuoteRegion(p: Product, payload: { country: string; region: string }) {
  if (!logisticsQuoteRegions(payload.country).includes(payload.region)) return
  selectedQuoteRegions.value[payload.country] = payload.region
  if (p.country === payload.country) normalizeRule(p, true)
  toast(`已切换为${payload.region}，渠道与报价已按该区运费重新匹配`)
}

function emptyQuotationProduct(): Product {
  return {
    id: 1, selected: true, name: '待查询采购商品', sku: '', logisticsAttribute: initialLogisticsAttribute,
    supplier: '待补充', image: '', physicalImage: '', stockStatus: '待确认', quantity: 1, purchase: 0,
    purchaseBaseUnitPrice: 0, purchaseInvoiceType: '', purchaseInvoiceRatePercent: 0, purchaseInvoiceTaxApplied: true, purchaseDataSource: 'standard', purchasePriceBasis: '',
    purchaseFreightPerUnit: 0,
    netWeight: 0,
    country: initialCountry, channel: initialChannel, rule: initialRule,
    manualFreight: false, freight: 30.16, margin: 21, memberMargin: 17, profitType: 'rate', fixedProfit: 0,
    weightSource: 'purchase', manualWeight: 0,
    volumetricEnabled: false, packageLengthCm: 0, packageWidthCm: 0, packageHeightCm: 0, volumeDivisor: 8000,
    discountEnabled: false, discountRate: 0, status: '待查询',
  }
}
const products = ref<Product[]>([emptyQuotationProduct()])
// Display-only sources: never part of draft payloads, quotation snapshots or save validation.
const singleFreightSource = shallowRef<PurchaseProductRecord>()
const bundleFreightSources = ref<Record<number, PurchaseProductRecord | undefined>>({})
const normalizedFreightSku = (sku: string) => sku.trim().toUpperCase().replace(/\s+/g, '')
const singleFreightWarning = computed(() => {
  const source = singleFreightSource.value
  if (props.batchCapture || fobActive.value || !isSingleQuotation(quoteMode.value) || draftNeedsQuery.value || productQueryBusy.value || purchaseQueryError.value || batchSampleSwitching.value || batchSampleError.value || !source
    || normalizedFreightSku(skuSearch.value) !== source.sku || products.value[0]?.sku !== source.sku) return null
  return getDomesticFreightWarning(source, monthlySalesEstimate.value)
})
let bundleItemId = 1
function bundleItemFromRecord(record?: PurchaseProductRecord, invoiceTaxApplied = true, tier = '10'): BundleQuoteItem {
  const quantityPerSet = 1
  const purchaseTier = normalizePurchaseTier(tier, monthlySalesEstimate.value)
  const pricing = record ? calculatePurchasePriceBreakdown(record, purchaseTier, invoiceTaxApplied) : null
  const id = bundleItemId++
  if (record) bundleFreightSources.value[id] = record
  return {
    id,
    purchaseTier,
    sku: record?.sku || '',
    name: record ? purchaseDisplayName(record) : '',
    supplier: record?.quotationOwner || '',
    image: record?.image || '',
    physicalImage: record?.physicalImage || '',
    stockStatus: record?.stockStatus ?? '',
    quantityPerSet,
    purchaseUnitPrice: pricing?.effectiveUnitPriceCny || 0,
    purchaseBaseUnitPrice: pricing?.baseUnitPriceCny || 0,
    purchaseDisplay: record ? legacyPurchaseDisplay(record, purchaseTier) : undefined,
    purchaseTierLabel: record ? calculateMonthlySalesTierLabel(purchaseTier, record) : '',
    purchaseInvoiceType: pricing?.invoiceType || '',
    purchaseInvoiceRatePercent: pricing?.invoiceRatePercent || 0,
    purchaseZeroTaxPointAdjustment: pricing?.priceSource === 'zero-tax-point',
    purchasePriceSource: pricing?.priceSource,
    purchaseInvoiceTaxApplied: pricing?.invoiceTaxApplied ?? invoiceTaxApplied,
    purchaseDataSource: record?.dataSource || 'standard',
    purchasePriceBasis: record?.purchasePriceBasis || '',
    customWeightKg: null,
    purchaseFreightPerUnit: record ? purchaseQuoteFreightUnit(record, purchaseTier) : 0,
    purchaseFreightLabel: record ? purchaseQuoteFreightLabel(record, purchaseTier) : '',
    weightKg: record?.weightKg || 0,
    status: record ? (record.status === '资料完整' ? '采购资料已加载' : record.status) : '待查询',
  }
}
const bundleItems = ref<BundleQuoteItem[]>([bundleItemFromRecord()])
const bundleFreightWarnings = computed(() => Object.fromEntries(bundleItems.value.map(item => {
  const source = bundleFreightSources.value[item.id]
  const warning = !props.batchCapture && !fobActive.value && isBundleQuotation(quoteMode.value) && source && normalizedFreightSku(item.sku) === source.sku
    ? getDomesticFreightWarning(source, item.purchaseTier) : null
  return [item.id, warning]
})))
const purchaseIssues = computed(() => {
  if (isSingleQuotation(quoteMode.value) && purchaseQueryError.value) return [purchaseQueryError.value]
  const skus = activePurchaseSkus()
  if (isSingleQuotation(quoteMode.value) && !skus.length && skuSearch.value) {
    const sku = skuSearch.value.replace(/\s+/g, '').toUpperCase()
    if (missingPurchaseSkus.has(sku) || purchaseRecords.value.some(record => record.sku === sku)) skus.push(sku)
  }
  return purchaseQuotationIssues(skus, purchaseRecords.value, missingPurchaseSkus)
})
const purchaseInvoiceNotice = ref<string[]>([])
function blockPendingPurchaseInvoice(record: PurchaseProductRecord) {
  if (!purchaseInvoicePending(record)) return false
  purchaseQueryError.value = `${record.sku}：${PURCHASE_INVOICE_PENDING_MESSAGE}`
  purchaseInvoiceNotice.value = [...new Set([...purchaseInvoiceNotice.value, record.sku])]
  return true
}
const purchaseTaxBlockReason = computed(() => purchaseIssues.value.join('；'))
function normalizedBundleSets(value: number) { return normalizedQuoteQuantity(value) }
function bundlePurchaseCost(sets = 1) {
  return calculateBundlePurchaseCost(bundleItems.value, purchaseRecords.value, monthlySalesEstimate.value, sets)
}
function bundleDomesticFreight(sets = 1) {
  return calculateBundleDomesticFreight(bundleItems.value, sets)
}
function bundleGoodsWeight(sets = 1) {
  return calculateBundleGoodsWeight(bundleItems.value, sets, specialPackagingWeightKg.value)
}
function bundleBaseWeight(sets = 1) {
  return calculateBundleBaseWeight(bundleItems.value, sets)
}
function bundlePackagingWeight(sets = 1) {
  return calculateBundlePackagingWeight(bundleItems.value, sets)
}
function singleBaseWeight(p: Product, quantity = Math.max(1, p.quantity)) {
  return manualMode.value ? (manualPricing.value ? manualQuantity(manualPricing.value, quantity).weightKg : 0) : calculateSingleBaseWeight(p, quantity)
}
function singlePackagingWeight(p: Product, quantity = Math.max(1, p.quantity)) {
  return manualMode.value ? 0 : calculateSinglePackagingWeight(p, quantity)
}
function singleActualWeight(p: Product, quantity = Math.max(1, p.quantity)) {
  return manualMode.value ? singleBaseWeight(p, quantity) : calculateSingleActualWeight(p, quantity, specialPackagingWeightKg.value)
}
function chargeWeight(p: Product) {
  if (isBundleQuotation(quoteMode.value)) return bundleGoodsWeight(1)
  return singleActualWeight(p)
}

function domesticFreight(p: Product) { return manualMode.value ? 0 : isBundleQuotation(quoteMode.value) ? bundleDomesticFreight(1) : productDecimal(p.purchaseFreightPerUnit, p.quantity) }
function totalCost(p: Product) { return manualMode.value ? sumDecimal(manualPricing.value?.costCny ?? 0, p.freight) : isBundleQuotation(quoteMode.value) ? sumDecimal(bundlePurchaseCost(1), bundleDomesticFreight(1), p.freight) : sumDecimal(p.purchase, p.purchaseFreightPerUnit, p.freight) }
function selectedGradeCoefficient(cost?: number) {
  if (!isWomensQuotation(quoteMode.value)) return customerGradeCoefficient(customerGradeSettings, selectedCustomerGrade.value)
  if (cost === undefined || !womensPricing.value?.enabled) return 0
  return womensPricingSample(womensPricing.value, cost, exchange.value.usd).coefficient
}
function salePrice(p: Product) { return productDecimal(totalCost(p), selectedGradeCoefficient(totalCost(p))) }
function usdPriceFromCny(cny: number) { return convertCnyToUsd(cny, exchange.value.usd) }
function taxResult(country: string, provider: string, baseQuoteCny: number, ruleName = '', channelKey = '', weightKg = products.value[0] ? chargeWeight(products.value[0]) : undefined, quantity?: number) {
  const rule = logisticsRuleForChannel(ruleName, channelKey)
  const relations = rule?.relations.filter(row => row.carrier === provider) || []
  const key = channelKey || (rule && relations.length === 1 ? financeChannelKey(rule.id, relations[0]!) : '')
  const fees = calculateFinanceQuoteFees(financeTaxSettings.value, financeSurchargeSettings.value, country, provider, usdPriceFromCny(baseQuoteCny), key, { weightKg, eurUsd: exchange.value.eurUsd, usdCny: exchange.value.usd, quantity, unit: isBundleQuotation(quoteMode.value) ? '套' : '件' })
  const operationFeeUsd = customerOperationFeeForQuantity(customerOperation.value.snapshot, quantity ?? 0)
  const totalUsd = operationFeeUsd === undefined ? null : applyCommissionThreshold(addCustomerOperationFee(fees.totalUsd, operationFeeUsd), commissionThreshold.value)
  return { ...fees, configured: totalUsd != null && fees.configured && customerOperation.value.configured, totalUsd: totalUsd ?? 0, label: operationFeeUsd === undefined ? '报价数量或客户操作费无效，请重新计算' : totalUsd == null ? COMMISSION_THRESHOLD_ERROR : customerOperation.value.configured ? fees.label : customerOperation.value.message }
}
function finalSalePrice(p: Product) { return quoteCnyFromUsd(taxResult(p.country, p.channel, salePrice(p), p.rule, p.selectedChannelKey, chargeWeight(p), isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)).totalUsd, exchange.value.usd) }
function estimatedProfit(p: Product) { return salePrice(p) - totalCost(p) }
function applyProductPurchasePricing(p: Product, record: PurchaseProductRecord, invoiceTaxApplied = p.purchaseInvoiceTaxApplied) {
  if (singleFreightSource.value?.sku === record.sku) singleFreightSource.value = record
  const effectiveInvoiceTaxApplied = record.dataSource === 'legacy_2026' ? true : invoiceTaxApplied
  const pricing = purchasePricingForMonthlySales(record, effectiveInvoiceTaxApplied)
  p.purchase = pricing.effectiveUnitPriceCny
  p.purchaseBaseUnitPrice = pricing.baseUnitPriceCny
  p.purchaseDisplay = legacyPurchaseDisplay(record, monthlySalesEstimate.value)
  p.purchaseTierLabel = calculateMonthlySalesTierLabel(monthlySalesEstimate.value, record)
  p.purchaseFreightPerUnit = purchaseQuoteFreightUnit(record, monthlySalesEstimate.value)
  p.purchaseFreightLabel = purchaseQuoteFreightLabel(record, monthlySalesEstimate.value)
  p.purchaseInvoiceType = pricing.invoiceType
  p.purchaseInvoiceRatePercent = pricing.invoiceRatePercent
  p.purchaseZeroTaxPointAdjustment = pricing.priceSource === 'zero-tax-point'
  p.purchasePriceSource = pricing.priceSource
  p.purchaseInvoiceTaxApplied = pricing.invoiceTaxApplied
  p.purchaseDataSource = record.dataSource
  p.purchasePriceBasis = record.purchasePriceBasis
}
function applyBundlePurchasePricing(item: BundleQuoteItem, record: PurchaseProductRecord, invoiceTaxApplied = item.purchaseInvoiceTaxApplied) {
  if (bundleFreightSources.value[item.id]?.sku === record.sku) bundleFreightSources.value[item.id] = record
  const effectiveInvoiceTaxApplied = record.dataSource === 'legacy_2026' ? true : invoiceTaxApplied
  item.purchaseTier = normalizePurchaseTier(item.purchaseTier, monthlySalesEstimate.value)
  const pricing = calculatePurchasePriceBreakdown(record, item.purchaseTier, effectiveInvoiceTaxApplied)
  item.purchaseUnitPrice = pricing.effectiveUnitPriceCny
  item.purchaseBaseUnitPrice = pricing.baseUnitPriceCny
  item.purchaseDisplay = legacyPurchaseDisplay(record, item.purchaseTier)
  item.purchaseTierLabel = calculateMonthlySalesTierLabel(item.purchaseTier, record)
  item.purchaseFreightPerUnit = purchaseQuoteFreightUnit(record, item.purchaseTier)
  item.purchaseFreightLabel = purchaseQuoteFreightLabel(record, item.purchaseTier)
  item.purchaseInvoiceType = pricing.invoiceType
  item.purchaseInvoiceRatePercent = pricing.invoiceRatePercent
  item.purchaseZeroTaxPointAdjustment = pricing.priceSource === 'zero-tax-point'
  item.purchasePriceSource = pricing.priceSource
  item.purchaseInvoiceTaxApplied = pricing.invoiceTaxApplied
  item.purchaseDataSource = record.dataSource
  item.purchasePriceBasis = record.purchasePriceBasis
}
function applyPurchaseRecord(p: Product, record: PurchaseProductRecord, invoiceTaxApplied = true) {
  singleFreightSource.value = record
  purchaseQueryError.value = ''
  p.sku = record.sku
  p.name = purchaseDisplayName(record)
  p.supplier = record.quotationOwner || '待补充'
  p.image = record.image
  p.physicalImage = record.physicalImage
  p.stockStatus = record.stockStatus ?? ''
  applyProductPurchasePricing(p, record, invoiceTaxApplied)
  p.netWeight = record.weightKg || 0
  p.manualWeight = record.weightKg || 0
  p.packageLengthCm = Math.max(0, Number(record.lengthCm) || 0)
  p.packageWidthCm = Math.max(0, Number(record.widthCm) || 0)
  p.packageHeightCm = Math.max(0, Number(record.heightCm) || 0)
  p.volumetricEnabled = false
  p.volumeDivisor = 8000
  p.status = record.status === '资料完整' ? '采购资料已加载' : record.status
}
const queryValidationFields = ref<string[]>([])
function conditionIssues(options: { includeSku: boolean; includeCategory: boolean }) {
  if (womensPricingBlock.value) return [{ key: 'womensPricing', message: womensPricingBlock.value }]
  const p = products.value[0]
  return validateQuotationConditions({
    customerName: customerName.value, quoteMode: quoteMode.value, sku: skuSearch.value, productCategory: productCategory.value,
    logisticsAttribute: p?.logisticsAttribute || '', allowedLogisticsAttributes: quotationAttributeOptions.value,
    customerGrade: selectedCustomerGrade.value, enabledCustomerGrades: customerGradeSettings.filter(item => item.enabled).map(item => item.grade),
    monthlySalesEstimate: monthlySalesEstimate.value, commissionThreshold: parseCommissionThreshold(commissionThreshold.value),
  }, options)
}
function blockConditionProgress(issues: Array<{ key: string; message: string }>) {
  queryValidationFields.value = issues.map(item => item.key)
  if (!issues.length) return false
  toast(`请先完成报价条件：${issues[0].message}`)
  locateValidationIssue(issues[0].key)
  return true
}
async function queryProduct() {
  if (props.batchCapture) {
    skuSearch.value = props.batchInitialSku || ''
    if (!skuSearch.value) { toast('请先在上方清单勾选需要报价的 SKU'); return }
  }
  if (blockConditionProgress(conditionIssues({ includeSku: true, includeCategory: false }))) return
  cancelQuoteLogistics()
  const normalizedSku = skuSearch.value.trim().toUpperCase().replace(/\s+/g, '')
  const request = ++productQueryGeneration
  productQueryAbort?.abort()
  const controller = new AbortController(); productQueryAbort = controller
  productQueryBusy.value = true
  singleFreightSource.value = undefined
  let candidates: PurchaseProductRecord[]
  try {
    const remote = await loadPurchaseProduct(normalizedSku, controller.signal)
    if (request !== productQueryGeneration || skuSearch.value.trim().toUpperCase().replace(/\s+/g, '') !== normalizedSku || !isSingleQuotation(quoteMode.value)) return
    rememberPurchase(remote); candidates = [remote]
  } catch (error) {
    if (controller.signal.aborted) return
    if (request !== productQueryGeneration || skuSearch.value.trim().toUpperCase().replace(/\s+/g, '') !== normalizedSku || !isSingleQuotation(quoteMode.value)) return
    purchaseQueryError.value = purchaseLookupError(normalizedSku, error)
    toast(purchaseQueryError.value)
    return
  } finally { if (request === productQueryGeneration) productQueryBusy.value = false }
  if (candidates.some(blockPendingPurchaseInvoice)) return
  const matches = candidates.filter(item => item.quoteReady)
  if (!matches.length) { purchaseQueryError.value = purchaseQuotationIssues([normalizedSku], candidates, missingPurchaseSkus).join('；'); toast(purchaseQueryError.value); return }
  const p = products.value[0]
  const restoredManualWeight = draftNeedsQuery.value && p.sku === normalizedSku && p.weightSource === 'manual' ? p.manualWeight : undefined
  applyPurchaseRecord(p, matches[0])
  if (restoredManualWeight !== undefined) p.manualWeight = restoredManualWeight
  skuSearch.value = matches[0].sku
  if (blockConditionProgress(conditionIssues({ includeSku: true, includeCategory: true }))) {
    p.channel = ''; p.rule = ''; p.selectedChannelKey = ''; p.freight = 0; p.status = '产品品类待补充'
    return
  }
  queryValidationFields.value = []
  const warning = matches[0].status === '资料完整' ? '' : `；${matches[0].status}`
  const duplicate = matches.length > 1 ? `；检测到${matches.length}条同SKU记录，当前采用第一条` : ''
  if (matches[0].weightKg != null && matches[0].purchasePriceCny != null) {
    toast(`已加载 ${matches[0].sku}；物流规则正在后台加载；是否有货：${matches[0].stockStatus}${warning}${duplicate}`)
    startQuoteLogisticsInBackground(p)
  } else {
    p.freight = 0
    toast(`已加载 ${matches[0].sku}；是否有货：${matches[0].stockStatus}${warning}${duplicate}`)
  }
}
async function queryBundleItem(item: BundleQuoteItem, options: { loadLogistics?: boolean; announce?: boolean } = {}) {
  const loadLogistics = options.loadLogistics !== false
  const announce = options.announce !== false
  if (loadLogistics) cancelQuoteLogistics()
  const preIssues = conditionIssues({ includeSku: false, includeCategory: false })
  if (!item.sku.trim()) preIssues.push({ key: 'sku', message: '请输入组合商品SKU' })
  if (blockConditionProgress(preIssues)) return false
  const normalizedSku = item.sku.trim().toUpperCase().replace(/\s+/g, '')
  const generation = (bundleQueryGenerations.get(item) || 0) + 1
  bundleQueryGenerations.set(item, generation)
  delete bundleFreightSources.value[item.id]
  let record: PurchaseProductRecord
  const isCurrentQuery = () => isBundleQuotation(quoteMode.value) && bundleQueryGenerations.get(item) === generation
    && bundleItems.value.includes(item) && item.sku.trim().toUpperCase().replace(/\s+/g, '') === normalizedSku
  try { record = await loadPurchaseProduct(normalizedSku) }
  catch (error) {
    if (isCurrentQuery()) {
      item.status = purchaseLookupError(normalizedSku, error)
      toast(item.status)
    }
    return false
  }
  if (!isCurrentQuery()) return false
  rememberPurchase(record)
  if (blockPendingPurchaseInvoice(record)) {
    item.status = purchaseQueryError.value
    return false
  }
  if (!record.quoteReady) {
    item.status = purchaseQuotationIssues([normalizedSku], [record], missingPurchaseSkus).join('；')
    toast(item.status)
    return false
  }
  const duplicate = bundleItems.value.find(other => other.id !== item.id && other.sku === record.sku)
  if (duplicate) {
    duplicate.quantityPerSet += normalizedBundleSets(item.quantityPerSet)
    bundleFreightSources.value[duplicate.id] = record
    applyBundlePurchasePricing(duplicate, record, true)
    removeBundleItem(item.id)
    updateBundleItemQuantity(duplicate)
    if (announce) toast(`${record.sku} 已存在，已合并到同一行并累加单套数量`)
    if (loadLogistics) startQuoteLogisticsInBackground(products.value[0])
    return true
  }
  item.sku = record.sku
  item.name = purchaseDisplayName(record)
  item.supplier = record.quotationOwner || '待补充'
  item.image = record.image
  item.physicalImage = record.physicalImage
  item.stockStatus = record.stockStatus ?? ''
  if (!draftNeedsQuery.value) item.customWeightKg = null
  item.weightKg = record.weightKg || 0
  bundleFreightSources.value[item.id] = record
  applyBundlePurchasePricing(item, record, true)
  item.status = record.status === '资料完整' ? '采购资料已加载' : record.status
  if (blockConditionProgress(conditionIssues({ includeSku: false, includeCategory: true }))) {
    item.status = '产品品类待补充'
    return false
  }
  queryValidationFields.value = []
  updateBundleItemQuantity(item, false)
  if (announce) toast(`已加入组合 SKU：${record.sku}；物流规则正在后台加载；是否有货：${record.stockStatus}`)
  if (loadLogistics) startQuoteLogisticsInBackground(products.value[0])
  return true
}
async function queryBundleItems() {
  const items = bundleItems.value.filter(item => item.sku.trim())
  if (!items.length) {
    const issues = conditionIssues({ includeSku: false, includeCategory: false })
    issues.push({ key: 'sku', message: '请至少输入一个组合商品 SKU' })
    blockConditionProgress(issues)
    return
  }
  cancelQuoteLogistics()
  let loaded = 0
  for (const item of [...items]) {
    if (await queryBundleItem(item, { loadLogistics: false, announce: false })) loaded += 1
  }
  if (loaded && isBundleQuotation(quoteMode.value)) {
    toast(`已处理 ${loaded} 个组合 SKU；物流规则正在后台加载`)
    startQuoteLogisticsInBackground(products.value[0])
  }
}
function addBundleItem() {
  bundleItems.value.push(bundleItemFromRecord())
}
function removeBundleItem(id: number) {
  if (bundleItems.value.length <= 1) return
  delete bundleFreightSources.value[id]
  bundleItems.value = bundleItems.value.filter(item => item.id !== id)
  normalizeRule(products.value[0], true)
}
function updateBundleItemQuantity(item: BundleQuoteItem, showToast = false) {
  item.quantityPerSet = normalizedBundleSets(item.quantityPerSet)
  const record = findPurchaseProduct(purchaseRecords.value, item.sku)
  if (record) applyBundlePurchasePricing(item, record)
  normalizeRule(products.value[0], true)
  if (showToast) toast(`已更新 ${item.sku} 的单套数量`)
}
function changeBundleItemTier(item: BundleQuoteItem, value: string) {
  item.purchaseTier = normalizePurchaseTier(value)
  const record = findPurchaseProduct(purchaseRecords.value, item.sku)
  if (record) applyBundlePurchasePricing(item, record)
  normalizeRule(products.value[0], true)
}
function updateBundleItemWeight(item: BundleQuoteItem) {
  const rawWeight = item.customWeightKg as number | string | null
  if (rawWeight !== null && rawWeight !== '') {
    item.customWeightKg = Math.max(0, Number(rawWeight) || 0)
  } else item.customWeightKg = null
  normalizeRule(products.value[0], true)
}
async function openBatchQuotation() {
  if (props.resumeQuoteId || props.batchCapture || savingQuotation.value || syncRefreshing.value) return
  try { await router.push('/quotation/batch-single') }
  catch { toast('批量报价页面打开失败，请重试') }
}
function changeQuoteMode(mode: QuotationMode | 'fob') {
  if (props.resumeQuoteId && (!draftSource.value || draftSource.value.quotationBatch)) return
  if (props.batchCapture && mode !== 'single') return
  if (mode === 'fob' && !canUseFob.value) return
  if (savingQuotation.value || syncRefreshing.value) return
  if (mode === 'fob') {
    productQueryGeneration++; productQueryAbort?.abort(); productQueryBusy.value = false
    cancelQuoteLogistics(); purchaseInvoiceNotice.value = []; fobInitial.value=undefined; fobDiscount.value='1'; fobKey.value++; fobActive.value = true
    fobStatus.value = '待查询SKU'; return
  }
  if (fobActive.value) { fobActive.value = false; draftNeedsQuery.value = true }
  const manualTransition = manualMode.value || isManualQuotation(mode)
  productQueryGeneration += 1; productQueryAbort?.abort(); productQueryBusy.value = false
  quoteMode.value = mode
  if (manualTransition) {
    purchaseInvoiceNotice.value = []
    manualQueried.value = false; draftNeedsQuery.value = !isManualQuotation(mode); manualPanelError.value = ''
    cancelQuoteLogistics()
    commonQuoteRows.value = []; templateQuoteRows.value = []
    modeSelections.value = { common: [], template: [] }
    restoredCommonSelections.value = []; restoredTemplateSelections.value = []; restoredSelectionVersion.value += 1
    const p = products.value[0]
    p.rule = ''; p.channel = ''; p.selectedChannelKey = ''; p.freight = 0; p.quantity = 1; p.status = '请选择条件并查询'
    toast('已切换为' + quotationModeLabels[mode]); return
  }
  products.value[0].quantity = 1
  normalizeRule(products.value[0], true)
  toast('已切换为' + quotationModeLabels[mode] + (isBundleQuotation(mode) ? '，报价数量按“套”计算' : ''))
}
function changeCustomerGrade(value: string) {
  if (savingQuotation.value || syncRefreshing.value) return
  const womens = value === 'WOMENS'
  if (womens && (manualMode.value || fobActive.value)) return
  if (!womens && !customerGradeSettings.some(item => item.enabled && item.grade === value)) return
  const mode = quotationModeForCustomer(quoteMode.value, womens)
  if (mode !== quoteMode.value && props.resumeQuoteId && (!draftSource.value || draftSource.value.quotationBatch)) return
  if (!womens) selectedCustomerGrade.value = value as CustomerGrade
  // Changing the pricing category must not reset products, quantities or quote-sheet columns.
  quoteMode.value = mode
}
function changeMonthlySalesEstimate(p: Product, value: string) {
  monthlySalesEstimate.value = value
  const record = findPurchaseProduct(purchaseRecords.value, p.sku)
  if (record) applyProductPurchasePricing(p, record)
  normalizeRule(p, true)
  toast(`已匹配${monthlySalesTierLabel()}，采购单价、国内运费与报价已更新`)
}
function availableQuoteCountries(p: Product) {
  return countriesAvailableForCategory(p.logisticsAttribute).map(country => country.name)
}
const loadedQuoteCountries = ref<string[]>([])
const countryLoads = ref(0)
const countryLoadError = ref('')
let countryGeneration = 0
let countryQueue: Promise<boolean> = Promise.resolve(true)
let initialLogisticsLoad: Promise<void> = Promise.resolve()
let countryController = new AbortController()
const requestedQuoteCountries = new Set<string>()
function resetCountryLoads() {
  countryGeneration += 1
  countryController.abort()
  countryController = new AbortController()
  loadedQuoteCountries.value = []
  countryLoadError.value = ''
  countryLoads.value = 0
  countryQueue = Promise.resolve(true)
}
function ensureCountries(countries: string[]): Promise<boolean> {
  if (!countries.length) return Promise.resolve(true)
  countries.forEach(country => requestedQuoteCountries.add(country))
  if (draftNeedsQuery.value || (logisticsLoadState.value === 'idle' && !hasQueriedQuotationProduct.value)) {
    return Promise.reject(new Error('请先查询商品，再加载报价渠道'))
  }
  if (productQueryBusy.value) return Promise.reject(new Error('商品资料正在查询，请稍候再加载渠道'))
  // The picker is also the retry entry point after the initial request failed.
  // Start recovery before capturing the generation because it resets the queue.
  // Concurrent pickers then await the same initial load, including their countries.
  if (['idle', 'error', 'stale'].includes(logisticsLoadState.value)) void ensureQuoteLogistics(products.value[0])
  const generation = countryGeneration
  countryLoads.value += 1
  const task = countryQueue.then(async () => {
    await initialLogisticsLoad
    if (generation !== countryGeneration) return false
    if (!['ready', 'empty'].includes(logisticsLoadState.value)) return false
    if (countries.every(country => loadedQuoteCountries.value.includes(country))) return true
    countryLoadError.value = ''
    try {
      const result = await loadAdditionalCountryRules({ attribute: products.value[0].logisticsAttribute,
        revision: logisticsRevision.value, countries: [...loadedQuoteCountries.value], rules: [...logisticsRules] },
      [...requestedQuoteCountries], countryController.signal)
      if (generation !== countryGeneration) return false
      if (!result.verified) throw new Error('无法确认最新物流版本，请重试')
      replaceLogisticsRules(result.rules, result.replacedSnapshot ? undefined : result.changedCountries)
      if (result.replacedSnapshot) {
        financePolicies.value = loadFinanceChannelPolicies()
        logisticsRulesGeneration.value += 1
      } else {
        countryRulesGeneration.invalidate(result.changedCountries)
      }
      loadedQuoteCountries.value = result.countries
      logisticsRevision.value = result.revision
      logisticsLoadState.value = result.rules.length ? 'ready' : 'empty'
      return true
    } catch (error) {
      if (generation === countryGeneration) countryLoadError.value = channelLoadErrorMessage(error)
      return false
    }
  }).finally(() => { if (generation === countryGeneration) countryLoads.value -= 1 })
  countryQueue = task
  return task
}
function channelLoadErrorMessage(error: unknown) {
  const message = error instanceof Error ? error.message : '渠道加载失败，请重试'
  return error instanceof ApiError && error.requestId && error.requestId !== 'unknown'
    ? `${message}（请求编号：${error.requestId}）` : message
}
function cancelQuoteLogistics() {
  resetCountryLoads()
  logisticsRequest?.abort()
  logisticsRequest = null
  replaceLogisticsRules([])
  logisticsRulesGeneration.value += 1
  logisticsLoadState.value = 'idle'
  logisticsLoadError.value = ''
}
function startQuoteLogisticsInBackground(p: Product) {
  draftNeedsQuery.value = false
  void ensureQuoteLogistics(p)
}
function ensureQuoteLogistics(p: Product) {
  if (draftNeedsQuery.value) return Promise.resolve()
  initialLogisticsLoad = runQuoteLogistics(p)
  return initialLogisticsLoad
}
async function runQuoteLogistics(p: Product) {
  resetCountryLoads()
  logisticsRequest?.abort()
  const controller = new AbortController()
  logisticsRequest = controller
  replaceLogisticsRules([])
  logisticsRulesGeneration.value += 1
  logisticsLoadState.value = 'loading'
  logisticsLoadError.value = ''
  p.channel = ''
  p.rule = ''; p.selectedChannelKey = ''
  p.freight = 0
  p.status = '正在加载当前商品所需物流规则'
  try {
    // Refresh both independently, then use this operation's verified manifest.
    // Promise.all also observes both failures if a SKU change aborts the load.
    const [, manifestResult] = await Promise.all([
      hydrateFinanceSettings({ force: Boolean(syncPending.value), signal: controller.signal }),
      loadPublishedLogisticsManifest({ signal: controller.signal }),
    ])
    controller.signal.throwIfAborted()
    applyLiveFinance()
    const selectedCountries = [...new Set([...requestedQuoteCountries,
      ...templateQuoteRows.value.map(row => row.country)])]
    let countries = buildQuoteLogisticsCountryQuery(financeCountrySettings.value, p.country, selectedCountries)
    if (!countries.length) {
      financeCountrySettings.value = loadFinanceCountrySettings()
      countries = buildQuoteLogisticsCountryQuery(financeCountrySettings.value, p.country, selectedCountries)
    }
    if (p.logisticsAttribute === '以色列') countries = ['以色列']
    const result = await loadPublishedLogisticsRules({ attribute: p.logisticsAttribute, countries }, { signal: controller.signal, manifestResult })
    if (controller.signal.aborted) return
    loadedQuoteCountries.value = countries
    logisticsRulesGeneration.value += 1
    financePolicies.value = loadFinanceChannelPolicies()
    financeTaxSettings.value = loadFinanceTaxSettings()
  financeSurchargeSettings.value = loadFinanceSurchargeSettings()
    logisticsRevision.value = result.revision
    logisticsLoadState.value = result.verified ? (result.rules.length ? 'ready' : 'empty') : 'stale'
    if (result.verified) reconcileRestoredChannels(p)
    if (!result.rules.length) {
      p.channel = ''; p.rule = ''; p.selectedChannelKey = ''; p.freight = 0
      p.status = result.verified ? '当前条件没有已发布物流渠道' : '无法确认最新物流版本，请重试'
      return
    }
    normalizeRule(p, true)
    if (!result.verified) p.status = '已使用缓存物流规则，仅可查看；联网确认版本后才能保存'
    syncPending.value = ''
    syncError.value = ''
  } catch (error) {
    if (controller.signal.aborted) return
    logisticsRulesGeneration.value += 1
    logisticsLoadState.value = 'error'
    logisticsLoadError.value = channelLoadErrorMessage(error)
    p.channel = ''; p.rule = ''; p.selectedChannelKey = ''; p.freight = 0; p.status = '物流规则加载失败'
  } finally {
    if (logisticsRequest === controller) logisticsRequest = null
  }
}
async function changeLogisticsAttribute(p: Product, attribute: string) {
  p.logisticsAttribute = attribute
  if (manualMode.value) { invalidateManualQuery(); return }
  if (p.sku || bundleItems.value.some(item => item.sku)) await ensureQuoteLogistics(p)
}
async function retryQuoteLogistics() { await ensureQuoteLogistics(products.value[0]) }
function rememberPurchase(record: PurchaseProductRecord) {
  missingPurchaseSkus.delete(record.sku)
  purchaseRecords.value = [record, ...purchaseRecords.value.filter(item => item.sku !== record.sku)]
}
function purchaseLookupError(sku: string, error: unknown) {
  purchaseRecords.value = purchaseRecords.value.filter(record => record.sku !== sku)
  if (error instanceof ApiError && error.status === 404 && error.code === 'NOT_FOUND') {
    missingPurchaseSkus.add(sku)
    return `采购数据里没有这个 SKU：${sku}`
  }
  missingPurchaseSkus.delete(sku)
  return error instanceof Error ? error.message : '采购资料读取失败，请重试'
}
function activePurchaseSkus() {
  if (manualMode.value) return []
  return [...new Set((isBundleQuotation(quoteMode.value) ? bundleItems.value.map(item => item.sku) : [products.value[0]?.sku || '']).filter(Boolean))].sort()
}
let liveVersionCheckSequence = 0
function onWomensPricingUpdated() { if (isWomensQuotation(quoteMode.value)) syncPending.value = '女装报价系数已更新' }
function changedAppliedFinance(latest: FinanceSettingVersions) { return changedFinanceSettings(appliedFinanceVersions, latest, isWomensQuotation(quoteMode.value) ? ['fob-pricing'] : ['fob-pricing', 'womens-pricing']) }
async function checkLiveVersions(signal?: AbortSignal, beforeSave = false) {
  const request = ++liveVersionCheckSequence
  try {
    // Editable bundle rows may contain unfinished expressions. Keep save-time checks strict.
    const skus = beforeSave ? activePurchaseSkus() : quotationPollingSkus(activePurchaseSkus())
    const key = draftSignature()
    const result = await loadQuotationSync(skus, signal)
    if (signal?.aborted || request !== liveVersionCheckSequence || key !== draftSignature() || logisticsLoadState.value === 'loading' || productQueryBusy.value) return false
    const changed: string[] = []
    // Validate every finance setting against the values actually applied to this page.
    // Older servers lack financeVersions; use a full refresh as a compatibility fallback.
    let latestFinanceVersions = result.financeVersions
    // Batch rows share finance settings, but each row still checks server versions.
    // Do not download the same full settings again when both snapshots match.
    const reuseBatchFinance = props.batchCapture && batchCalculationActive && financeSettingsAreHydrated()
      && latestFinanceVersions && Object.keys(appliedFinanceVersions).length > 0
      && Object.keys(appliedFinanceVersions).every(key => Object.prototype.hasOwnProperty.call(latestFinanceVersions, key))
      && !changedAppliedFinance(latestFinanceVersions).length
      && !changedAppliedFinance(financeSettingVersions()).length
    if ((beforeSave && !reuseBatchFinance) || !latestFinanceVersions) {
      await hydrateFinanceSettings({ force: true, signal })
      latestFinanceVersions = financeSettingVersions()
    }
    changed.push(...new Set([
      ...(result.financeVersions ? changedAppliedFinance(result.financeVersions) : []),
      ...changedAppliedFinance(latestFinanceVersions),
    ]))
    if (!draftNeedsQuery.value && skus.some(sku => !result.purchaseVersions[sku] || result.purchaseVersions[sku] !== purchaseRevision(findPurchaseProduct(purchaseRecords.value, sku)))) changed.push('采购资料')
    const newerLogistics = !draftNeedsQuery.value && Boolean(logisticsRevision.value && result.logisticsRevision !== logisticsRevision.value)
    // A library revision is only a signal to check. It is never itself a save blocker.
    if ((newerLogistics || beforeSave) && savedQuoteRows.value.length) {
      try { await checkSelectedLogistics({ logisticsAttribute: products.value[0].logisticsAttribute, customQuoteQuantity: Math.max(1, customQuoteQuantity.value || 1), quoteOptions: buildQuoteOptions() }, signal) }
      catch (error) {
        if (error instanceof ApiError && [409, 422].includes(error.status)) changed.push(`已选渠道核验未通过：${error.message}${error.requestId ? `（核验编号：${error.requestId}）` : ''}`)
        else throw error
      }
    }
    if (signal?.aborted || request !== liveVersionCheckSequence || key !== draftSignature()) return false
    syncPending.value = changed.join('、')
    syncError.value = ''
    if (newerLogistics && !changed.length && !beforeSave) {
      // Fetch in the background without clearing the working quote or disabling Save.
      const p = products.value[0]
      const countries = buildQuoteLogisticsCountryQuery(financeCountrySettings.value, p.country,
        [...loadedQuoteCountries.value, ...requestedQuoteCountries,
          ...templateQuoteRows.value.map(row => row.country)])
      const latest = await loadPublishedLogisticsRules({ attribute: p.logisticsAttribute, countries }, { signal, apply: false })
      if (!latest.verified || signal?.aborted || request !== liveVersionCheckSequence || key !== draftSignature() || quoteLogisticsBusy()) return false
      if (savedQuoteRows.value.length) {
        try {
          const checked = await checkSelectedLogistics({ logisticsAttribute: p.logisticsAttribute, customQuoteQuantity: Math.max(1, customQuoteQuantity.value || 1), quoteOptions: buildQuoteOptions() }, signal)
          if (signal?.aborted || request !== liveVersionCheckSequence || key !== draftSignature()) return false
          if (checked.revision !== latest.revision) return true
        } catch (error) {
          if (signal?.aborted || request !== liveVersionCheckSequence || key !== draftSignature()) return false
          if (error instanceof ApiError && [409,422].includes(error.status)) { syncPending.value = `已选渠道核验未通过：${error.message}${error.requestId ? `（核验编号：${error.requestId}）` : ''}`; return false }
          throw error
        }
      }
      if (signal?.aborted || request !== liveVersionCheckSequence || key !== draftSignature()) return false
      replaceLogisticsRules(latest.rules)
      financePolicies.value = loadFinanceChannelPolicies()
      loadedQuoteCountries.value = countries
      logisticsRulesGeneration.value++
      logisticsRevision.value = latest.revision
      logisticsLoadState.value = latest.rules.length ? 'ready' : 'empty'
    }
    return changed.length === 0
  } catch (error) {
    if (signal?.aborted || request !== liveVersionCheckSequence) return false
    throw error
  }
}
function quoteLogisticsBusy() { return logisticsLoadState.value === 'loading' || countryLoads.value > 0 }
function applyLiveFinance() {
  customerOperationSettings.value = loadCustomerOperationSettings()
  financePolicies.value = loadFinanceChannelPolicies()
  financeCountrySettings.value = loadFinanceCountrySettings()
  financeTaxSettings.value = loadFinanceTaxSettings()
  financeSurchargeSettings.value = loadFinanceSurchargeSettings()
  womensPricing.value = loadWomensPricing()
  customerGradeSettings.splice(0, customerGradeSettings.length, ...loadCustomerGradeSettings())
  if (!customerGradeSettings.some(item => item.enabled && item.grade === selectedCustomerGrade.value)) {
    selectedCustomerGrade.value = customerGradeSettings.find(item => item.enabled)?.grade || 'S'
  }
  const rate = loadFinanceExchangeRate()
  exchange.value = { ...exchange.value, usd: rate.usdCny, eurUsd: rate.eurUsd, updatedAt: rate.updatedAt }
  appliedFinanceVersions = financeSettingVersions()
}
async function reloadLiveConfiguration() {
  await hydrateFinanceSettings({ force: true })
  await loadPublishedLogisticsManifest({ allowStale: false })
  applyLiveFinance()
  readiness.value = await loadQuotationReadiness()
}
async function updateLiveQuotation() {
  if (syncRefreshing.value || savingQuotation.value) return
  syncRefreshing.value = true
  const payload = draftPayload()
  try {
    await flushDraft()
    if (draftNeedsQuery.value) {
      await reloadLiveConfiguration()
      syncPending.value = ''; syncError.value = ''
      return
    }
    const freshPurchases = new Map<string, PurchaseProductRecord | undefined>(await Promise.all(activePurchaseSkus().map(async sku => {
      try { return [sku, await loadPurchaseProduct(sku)] as const }
      catch (error) { if (error instanceof ApiError && error.status === 404 && error.code === 'NOT_FOUND') return [sku, undefined] as const; throw error }
    })))
    await reloadLiveConfiguration()
    purchaseRecords.value = []
    await applyDraftPayload(payload, freshPurchases, { restoreQuotation: true })
    draftReady.value = true
    markDraftDirty()
    await checkLiveVersions()
    toast(syncPending.value ? '资料再次更新，请重新核对' : '已按最新资料更新报价，请核对价格后保存')
  } catch (error) { syncError.value = error instanceof Error ? error.message : '更新失败，请重试' }
  finally { draftReady.value = true; syncRefreshing.value = false }
}
function normalizeRule(p: Product, silent = false) {
  if (manualMode.value && (!manualQueried.value || !manualPricing.value)) { p.rule = ''; p.selectedChannelKey = ''; p.channel = ''; p.freight = 0; return }
  if (draftNeedsQuery.value) { p.status = '已恢复报价条件，请点击查询商品'; return }
  if (logisticsLoadState.value === 'loading') { p.status = '正在加载当前商品所需物流规则'; return }
  if (!financeSettingsAreHydrated()) { p.status = financeSettingsAreLoading() ? '财务设置正在读取，请稍候' : '财务设置读取失败，请重试'; return }
  if (logisticsLoadState.value === 'error') { p.status = '物流规则加载失败，请重试'; return }
  if (purchaseTaxBlockReason.value) { p.channel = ''; p.rule = ''; p.selectedChannelKey = ''; p.freight = 0; p.status = purchaseTaxBlockReason.value; return }
  const policyCountries = availableQuoteCountries(p)
  if (!policyCountries.includes(p.country)) p.country = policyCountries[0] || ''
  if (!p.country) {
    p.channel = ''
    p.rule = ''; p.selectedChannelKey = ''
    p.freight = 0
    p.status = `财务未配置“${p.logisticsAttribute}”物流属性的可发国家与渠道`
    return
  }
  let best = bestLogisticsOption(p, p.country)
  // A country awaiting zone selection must not hide another country's usable channel.
  if (!best) for (const country of policyCountries) {
    const candidate = bestLogisticsOption(p, country)
    if (candidate) { p.country = country; best = candidate; break }
  }
  if (!best) {
    p.channel = ''
    p.rule = ''; p.selectedChannelKey = ''
    p.freight = 0
    p.status = `当前重量、分区及物流属性下暂无可用渠道：${p.logisticsAttribute}`
    return
  }
  selectedQuoteRegions.value[p.country] = best.quoteRegion || ''
  p.channel = best.carrier
  p.rule = best.rule
  p.selectedChannelKey = best.channelKey
  p.freight = best.freight
  p.manualFreight = false
  p.status = '已自动采用最低报价渠道'
  if (!silent) toast(`已自动采用最低报价渠道“${best.rule}”，报价 ¥${best.finalQuoteCny.toFixed(2)}`)
}
function refreshFinanceCountrySettings(event?: Event) {
  if (event instanceof StorageEvent && event.key && event.key !== 'milano.finance-country-classification.v1') return
  financeCountrySettings.value = loadFinanceCountrySettings()
  products.value.forEach(product => normalizeRule(product, true))
}
function refreshFinanceTaxSettings(event?: Event) {
  if (event instanceof StorageEvent && event.key && event.key !== 'milano.finance-tax-settings.v1') return
  financeTaxSettings.value = loadFinanceTaxSettings()
  financeSurchargeSettings.value = loadFinanceSurchargeSettings()
  customerOperationSettings.value = loadCustomerOperationSettings()
  products.value.forEach(product => normalizeRule(product, true))
}
async function reorderCommonCountries(countries: string[]) {
  const order = new Map(countries.map((country, index) => [country, (index + 1) * 10]))
  financeCountrySettings.value.forEach(setting => {
    const sortOrder = order.get(setting.country)
    if (sortOrder != null && setting.enabled && setting.stage === 'common') setting.sortOrder = sortOrder
  })
  financeCountrySettings.value = await saveFinanceCountrySettings(financeCountrySettings.value)
  toast('常用国家顺序已保存')
}
function selectionFromRows(rows: QuotationMatrixRow[]): DraftChannelSelection[] {
  return draftSelection(rows.map(row => ({ country: row.country, quoteRegion: row.quoteRegion, channelKey: row.channelKey, rule: row.rule, carrier: row.carrier, transport: row.transport })))
}
function draftPayload(): QuotationDraftPayload {
  const p = products.value[0] || emptyQuotationProduct()
  const primary = [...commonQuoteRows.value, ...templateQuoteRows.value, ...Object.values(modeSelections.value).flat()]
    .find(row => row.country === p.country && (p.selectedChannelKey ? row.channelKey === p.selectedChannelKey : row.rule === p.rule && row.carrier === p.channel) && (row.quoteRegion || '') === quoteRegionForCountry(p.country))
  return {
    schemaVersion: 2,
    priorityProcessing: priorityProcessing.value,
    customerName: customerName.value,
    selectedCustomerId: selectedCustomerId.value,
    quoteMode: quoteMode.value,
    ...(quoteMode.value === 'shipping-only' ? { shippingNote: shippingNote.value } : {}),
    ...(manualMode.value ? { manualPricing: { costCny: quoteMode.value === 'shipping-only' ? 0 : manualDecimal(manualCost.value, 2), weightGrams: manualDecimal(manualWeightGrams.value, 3) } } : {}),
    skuSearch: manualMode.value ? '' : skuSearch.value,
    productCategory: productCategory.value,
    logisticsAttribute: p.logisticsAttribute,
    selectedCustomerGrade: selectedCustomerGrade.value,
    monthlySalesEstimate: monthlySalesEstimate.value, commissionThreshold: parseCommissionThreshold(commissionThreshold.value),
    specialPackagingGrams: manualMode.value ? 0 : parseSpecialPackagingGrams(specialPackagingGrams.value),
    customQuoteQuantity: Math.max(1, Math.floor(customQuoteQuantity.value || 1)),
    quoteMatrixMode: quoteMatrixMode.value,
    selectedQuoteRegions: { ...selectedQuoteRegions.value },
    product: {
      sku: manualMode.value ? '' : p.sku,
      purchaseInvoiceTaxApplied: p.purchaseInvoiceTaxApplied,
      quantity: Math.max(1, Math.floor(p.quantity || 1)),
      weightSource: p.weightSource,
      manualWeight: Math.max(0, Number(p.manualWeight) || 0),
      volumetricEnabled: p.volumetricEnabled,
      packageLengthCm: Math.max(0, Number(p.packageLengthCm) || 0),
      packageWidthCm: Math.max(0, Number(p.packageWidthCm) || 0),
      packageHeightCm: Math.max(0, Number(p.packageHeightCm) || 0),
      volumeDivisor: Math.max(1, Number(p.volumeDivisor) || 8000),
      primaryCountry: p.country,
      primaryChannelKey: primary?.channelKey || '',
      primaryRule: p.rule,
      primaryCarrier: p.channel,
    },
    bundleItems: manualMode.value ? [] : bundleItems.value.map(item => ({ sku: item.sku, purchaseTier: normalizePurchaseTier(item.purchaseTier, monthlySalesEstimate.value), quantityPerSet: normalizedBundleSets(item.quantityPerSet), customWeightKg: item.customWeightKg == null ? null : Math.max(0, Number(item.customWeightKg) || 0), purchaseInvoiceTaxApplied: item.purchaseInvoiceTaxApplied })),
    commonSelections: modeSelections.value.common,
    specifiedSelections: [], // Legacy wire field; new quotes only use common/template.
    templateSelections: modeSelections.value.template,
    activeTemplate: activeTemplateSnapshot.value ? { ...activeTemplateSnapshot.value } : null,
  }
}
function draftSignature() { return JSON.stringify(draftPayload()) }
function markDraftDirty(signature = draftSignature()) {
  if (!draftReady.value) return
  // Ordinary quotes live only in this page until explicitly submitted.
  if (!draftSource.value) {
    draftDirty = signature !== lastSavedDraftSignature
    draftStatus.value = draftDirty ? 'dirty' : 'idle'
    return
  }
  if (signature === lastSavedDraftSignature && !draftDirty && draftStatus.value !== 'error') return
  draftDirty = true
  if (draftStatus.value === 'conflict' || resolvingDraftConflict.value) return
  draftStatus.value = 'dirty'
  draftError.value = ''
  window.clearTimeout(draftTimer)
  draftTimer = window.setTimeout(() => { void flushDraft().catch(() => undefined) }, 800)
}
async function flushDraft() {
  if (props.batchCapture) return
  if (!draftSource.value) return
  if (draftStatus.value === 'conflict' || resolvingDraftConflict.value) throw new Error('草稿版本冲突，请先处理冲突；当前输入已保留')
  if (!draftReady.value || (!draftDirty && draftSignature() === lastSavedDraftSignature)) return
  if (draftSavePromise) return draftSavePromise
  draftSavePromise = (async () => {
    while (draftDirty || draftSignature() !== lastSavedDraftSignature) {
      const payload = draftPayload()
      const signature = JSON.stringify(payload)
      draftDirty = false
      draftStatus.value = 'saving'
      draftError.value = ''
      try {
        if (specialPackagingError.value) throw new Error(specialPackagingError.value)
        if (commissionError.value) throw new Error(commissionError.value)
        const saved = await saveQuotationDraft(payload, draftVersion.value, draftSource.value?.id)
        draftVersion.value = saved.version
        draftUpdatedAt.value = saved.updatedAt || new Date().toISOString()
        lastSavedDraftSignature = signature
        draftStatus.value = 'saved'
        if (draftSignature() !== signature) draftDirty = true
      } catch (error) {
        draftDirty = true
        draftError.value = error instanceof Error ? error.message : '草稿保存失败'
        if (error instanceof ApiError && error.status === 409) {
          window.clearTimeout(draftTimer)
          draftStatus.value = 'conflict'
          showDraftConflictDialog.value = true
        } else draftStatus.value = 'error'
        throw error
      }
    }
  })().finally(() => { draftSavePromise = null })
  return draftSavePromise
}
async function recordForDraftSku(sku: string, freshPurchases?: Map<string, PurchaseProductRecord | undefined>) {
  const normalized = sku.trim().toUpperCase().replace(/\s+/g, '')
  if (!normalized) return undefined
  if (freshPurchases?.has(normalized)) {
    const record = freshPurchases.get(normalized)
    if (record) rememberPurchase(record)
    else {
      purchaseRecords.value = purchaseRecords.value.filter(item => item.sku !== normalized)
      missingPurchaseSkus.add(normalized)
    }
    return record
  }
  let record: PurchaseProductRecord
  try { record = await loadPurchaseProduct(normalized); rememberPurchase(record) }
  catch (error) {
    purchaseLookupError(normalized, error)
    if (missingPurchaseSkus.has(normalized)) return undefined
    throw error
  }
  return record
}
async function applyDraftPayload(payload: QuotationDraftPayload, freshPurchases?: Map<string, PurchaseProductRecord | undefined>, options: { restoreQuotation?: boolean; preserveInputs?: boolean } = {}) {
  singleFreightSource.value = undefined
  bundleFreightSources.value = {}
  const migrated = migrateDraftMatrix(payload)
  payload = migrated
  // During batch generation only, keep the already loaded common rule slice.
  // Weight and purchase costs are recalculated below; save preparation still
  // validates every SKU and its selected logistics against the server.
  const reuseBatchLogistics = props.batchCapture && batchCalculationActive && options.restoreQuotation
    && logisticsLoadState.value === 'ready' && !countryLoads.value && !countryLoadError.value
    && !syncPending.value && !syncError.value && !logisticsRebuilding.value
    && products.value[0]?.logisticsAttribute === quotationLogisticsAttribute(payload.logisticsAttribute || '')
    && [...(payload.commonSelections || []), ...(payload.templateSelections || [])]
      .every(selection => loadedQuoteCountries.value.includes(selection.country))
    && (!payload.product?.primaryCountry || loadedQuoteCountries.value.includes(payload.product.primaryCountry))
  priorityProcessing.value = payload.priorityProcessing === true
  draftReady.value = false
  draftNeedsQuery.value = !options.restoreQuotation
  productQueryGeneration += 1
  productQueryAbort?.abort()
  productQueryBusy.value = false
  if (!reuseBatchLogistics) cancelQuoteLogistics()
  draftChannelNotice.value = ''
  quoteMode.value = normalizeQuotationMode(payload.quoteMode)
  shippingNote.value = quoteMode.value === 'shipping-only' ? normalizeShippingNote(payload.shippingNote) : ''
  manualQueried.value = false
  manualCost.value = payload.manualPricing?.costCny == null ? '' : String(payload.manualPricing.costCny)
  manualWeightGrams.value = payload.manualPricing?.weightGrams == null ? '' : String(payload.manualPricing.weightGrams)
  customerName.value = String(payload.customerName || '').slice(0, 120)
  selectedCustomerId.value = String(payload.selectedCustomerId || '')
  skuSearch.value = String(payload.skuSearch || '').trim().toUpperCase()
  selectedCustomerGrade.value = customerGradeSettings.some(item => item.enabled && item.grade === payload.selectedCustomerGrade) ? payload.selectedCustomerGrade as CustomerGrade : (customerGradeSettings.find(item => item.enabled)?.grade || 'S') as CustomerGrade
  specialPackagingGrams.value = payload.specialPackagingGrams === undefined ? '' : String(payload.specialPackagingGrams)
  commissionThreshold.value = payload.commissionThreshold === undefined ? '1' : String(payload.commissionThreshold ?? '')
  monthlySalesEstimate.value = ['10', '100', '100+', 'tier4', 'tier5'].includes(payload.monthlySalesEstimate) ? payload.monthlySalesEstimate : '10'
  customQuoteQuantity.value = Math.max(1, Math.floor(Number(payload.customQuoteQuantity) || 1))
  quoteMatrixMode.value = migrated.quoteMatrixMode
  selectedQuoteRegions.value = Object.fromEntries(Object.entries(payload.selectedQuoteRegions || {})
    .filter(([, region]) => typeof region === 'string')) as Record<string, string>
  const p = reactive(emptyQuotationProduct())
  p.logisticsAttribute = quotationLogisticsAttribute(payload.logisticsAttribute || '')
  const singleSku = payload.product?.sku || payload.skuSearch
  if (draftNeedsQuery.value) {
    // Server drafts restore input conditions only. Reissue/live refresh explicitly
    // opt into restoring a quotation; ordinary navigation must never select routes.
    skuSearch.value = String(payload.skuSearch || singleSku || '').trim().toUpperCase()
    p.sku = String(singleSku || '').trim().toUpperCase()
    p.quantity = Math.max(1, Math.floor(Number(payload.product?.quantity) || 1))
    p.weightSource = payload.product?.weightSource === 'manual' ? 'manual' : 'purchase'
    p.manualWeight = Math.max(0, Number(payload.product?.manualWeight) || 0)
    p.purchaseInvoiceTaxApplied = payload.product?.purchaseInvoiceTaxApplied === true
    p.status = '已恢复报价条件，请点击查询商品'
    products.value = [p]
    bundleItems.value = isBundleQuotation(payload.quoteMode) ? (payload.bundleItems || []).map(saved => ({
      ...bundleItemFromRecord(undefined, saved.purchaseInvoiceTaxApplied === true, normalizePurchaseTier(saved.purchaseTier, monthlySalesEstimate.value)),
      sku: String(saved.sku || '').trim().toUpperCase(), quantityPerSet: normalizedBundleSets(saved.quantityPerSet),
      customWeightKg: saved.customWeightKg == null ? null : Math.max(0, Number(saved.customWeightKg) || 0),
    })) : [bundleItemFromRecord()]
    if (!bundleItems.value.length) bundleItems.value = [bundleItemFromRecord()]
    selectedQuoteRegions.value = {}
    requestedQuoteCountries.clear()
    modeSelections.value = { common: [], template: [] }
    commonQuoteRows.value = []; templateQuoteRows.value = []
    restoredCommonSelections.value = []; restoredTemplateSelections.value = []
    activeTemplateSnapshot.value = null
    restoredSelectionVersion.value += 1
    draftRestored.value = true
    await nextTick()
    return
  }
  let restoredFromPurchase = false
  if (isSingleQuotation(quoteMode.value) && singleSku) {
    const record = await recordForDraftSku(singleSku, freshPurchases)
    if (record?.quoteReady) {
      applyPurchaseRecord(p, record, payload.product?.purchaseInvoiceTaxApplied === true)
      restoredFromPurchase = true
      skuSearch.value = record.sku
    } else skuSearch.value = singleSku
  }
  const productState = payload.product
  if (productState) {
    p.quantity = Math.max(1, Math.floor(Number(productState.quantity) || 1))
    p.weightSource = productState.weightSource === 'manual' ? 'manual' : 'purchase'
    p.manualWeight = Math.max(0, Number(productState.manualWeight) || 0)
    p.volumeDivisor = Math.max(1, Number(productState.volumeDivisor) || 8000)
    if (!restoredFromPurchase || options.preserveInputs) {
      p.packageLengthCm = Math.max(0, Number(productState.packageLengthCm) || 0)
      p.packageWidthCm = Math.max(0, Number(productState.packageWidthCm) || 0)
      p.packageHeightCm = Math.max(0, Number(productState.packageHeightCm) || 0)
      p.volumetricEnabled = options.preserveInputs ? productState.volumetricEnabled === true : false
    }
  }
  if (isBundleQuotation(quoteMode.value)) {
    const restoredItems: BundleQuoteItem[] = []
    for (const savedItem of payload.bundleItems || []) {
      const record = await recordForDraftSku(savedItem.sku, freshPurchases)
      const item = bundleItemFromRecord(record?.quoteReady ? record : undefined, savedItem.purchaseInvoiceTaxApplied === true, normalizePurchaseTier(savedItem.purchaseTier, monthlySalesEstimate.value))
      item.sku = record?.sku || String(savedItem.sku || '').trim().toUpperCase()
      item.quantityPerSet = normalizedBundleSets(savedItem.quantityPerSet)
      item.customWeightKg = savedItem.customWeightKg == null ? null : Math.max(0, Number(savedItem.customWeightKg) || 0)
      restoredItems.push(item)
    }
    bundleItems.value = restoredItems.length ? restoredItems : [bundleItemFromRecord()]
  } else bundleItems.value = [bundleItemFromRecord()]
  modeSelections.value = {
    common: draftSelection(payload.commonSelections || []),
    template: draftSelection(payload.templateSelections || []),
  }
  Object.values(modeSelections.value).flat().forEach(selection => requestedQuoteCountries.add(selection.country))
  restoredCommonSelections.value = draftSelection(payload.commonSelections || [])
  restoredTemplateSelections.value = draftSelection(payload.templateSelections || [])
  activeTemplateSnapshot.value = payload.activeTemplate?.id ? { id: String(payload.activeTemplate.id), name: String(payload.activeTemplate.name || '个人报价模板') } : null
  products.value = [p]
  if (manualMode.value) manualQueried.value = !!manualPricing.value
  const hasRestoredProduct = manualMode.value ? manualQueried.value : isBundleQuotation(quoteMode.value)
    ? bundleItems.value.some(item => Boolean(item.sku))
    : Boolean(p.sku)
  if (hasRestoredProduct && (manualMode.value || productCategory.value)) {
    if (reuseBatchLogistics) {
      reconcileRestoredChannels(p)
      normalizeRule(p, true)
    } else await ensureQuoteLogistics(p)
    const primaryRows = productState?.primaryCountry ? countryQuoteRows(productState.primaryCountry).filter(row => sameQuotationRegion(payload.selectedQuoteRegions?.[productState.primaryCountry!] || '', row.quoteRegion || '')) : []
    const primary = primaryRows.find(row => productState?.primaryChannelKey && row.channelKey === productState.primaryChannelKey)
      || (!productState?.primaryChannelKey ? primaryRows.find(row => row.rule === productState?.primaryRule && row.carrier === productState?.primaryCarrier) : undefined)
    if (primary) { selectedQuoteRegions.value[primary.country] = primary.quoteRegion || ''; p.country = primary.country; p.rule = primary.rule; p.selectedChannelKey = primary.channelKey; p.channel = primary.carrier; p.freight = primary.freight; p.status = '已恢复草稿并按当前规则重新计算' }
    else if (productState?.primaryChannelKey) { p.rule = ''; p.selectedChannelKey = ''; p.channel = ''; p.freight = 0; p.status = '原渠道已停用或不可用，将从当前报价清单补齐可用首选'; }
  }
  restoredSelectionVersion.value += 1
  draftRestored.value = true
  await nextTick()
}
function reconcileRestoredChannels(p: Product) {
  // Only run after a verified load. An empty/loading/failed cache is not evidence
  // that the user's saved channels are no longer authorized.
  const allowedByCountry = new Map<string, Set<string>>()
  const keep = (selection: DraftChannelSelection) => {
    if (!loadedQuoteCountries.value.includes(selection.country)) return true
    if (!allowedByCountry.has(selection.country)) {
      allowedByCountry.set(selection.country, financeAllowedChannelKeys(financePolicies.value, p.logisticsAttribute, selection.country))
    }
    const allowed = allowedByCountry.get(selection.country)!
    if (selection.channelKey) return allowed.has(selection.channelKey)
    return logisticsRules.some(rule => rule.name === selection.rule && rule.relations.some(relation =>
      relation.carrier === selection.carrier && relation.channel === selection.transport
      && allowed.has(financeChannelKey(rule.id, relation))))
  }
  const unavailableLabels: string[] = []
  for (const mode of ['common', 'template'] as const) {
    const previous = modeSelections.value[mode]
    unavailableLabels.push(...previous.filter(selection => !keep(selection)).map(selection => [selection.country, selection.quoteRegion, selection.carrier, selection.transport || selection.rule].filter(Boolean).join(' · ')))
  }
  // Keep the selection identities so both matrices retain unavailable rows with
  // blank prices. Their status is informational; other quoted rows remain savable.
  draftChannelNotice.value = unavailableLabels.length
    ? `以下 ${unavailableLabels.length} 个渠道已停用或未获当前物流属性“${p.logisticsAttribute}”授权：${[...new Set(unavailableLabels)].join('；')}。保留渠道及停用提示，不采用旧价，不影响其他可用渠道保存报价。`
    : ''
}
async function establishDraftBaseline(status: 'idle' | 'saved') {
  await nextTick()
  await new Promise(resolve => window.setTimeout(resolve, 0))
  lastSavedDraftSignature = draftSignature()
  draftDirty = false
  draftStatus.value = status
  draftReady.value = true
}
async function loadAndRestoreDraft() {
  draftStatus.value = 'loading'
  draftInitializationFailed.value = false
  const state = await loadQuotationDraft()
  if (props.resumeQuoteId && (!state.exists || !state.payload || state.sourceQuote?.id !== props.resumeQuoteId)) {
    throw new Error('该撤回编辑已结束或关联已变化，请从小铃铛重新选择待办')
  }
  // A new quotation must not silently become a resubmission of another record.
  // Only the dedicated, record-specific entry can restore the withdrawn draft.
  if (!props.resumeQuoteId) state.sourceQuote = undefined
  draftSource.value = state.sourceQuote
  draftVersion.value = state.sourceQuote ? state.version : -1
  draftUpdatedAt.value = state.sourceQuote ? state.updatedAt || '' : ''
  if (state.sourceQuote && state.exists && state.payload) {
    await applyDraftPayload(state.payload, undefined, { restoreQuotation: true })
    await establishDraftBaseline('saved')
  } else {
    if (!route.query.reissue) {
      const customer = loadLastQuotationCustomer(currentAuthUser.value.id)
      if (customer) {
        customerName.value = customer.name
        selectedCustomerId.value = customer.selectedCustomerId
      }
    }
    await establishDraftBaseline('idle')
  }
  return state.sourceQuote ? state : { exists: false, payload: null, version: -1, updatedAt: null }
}
async function resetLocalDraft(customer?: LastQuotationCustomer) {
  if (!props.batchCapture && currentAuthUser.value.id) clearQuotationUpdateRecovery(recoveryScope())
  recoveryPending.value = null
  recoveryNotice.value = ''
  priorityProcessing.value = false
  submitOrdinaryQuotation = quotationSubmitter()
  draftNeedsQuery.value = false
  draftChannelNotice.value = ''
  reissueSource.value = ''
  draftSource.value = undefined
  purchaseQueryError.value = ''
  modeSelections.value = { common: [], template: [] }
  draftReady.value = false
  window.clearTimeout(draftTimer)
  draftError.value = ''
  showDraftConflictDialog.value = false
  customerName.value = customer?.name || ''
  selectedCustomerId.value = customer?.selectedCustomerId || ''
  skuSearch.value = ''
  monthlySalesEstimate.value = '10'
  specialPackagingGrams.value = ''
  commissionThreshold.value = '1'
  selectedCustomerGrade.value = (customerGradeSettings.find(item => item.enabled)?.grade || 'S') as CustomerGrade
  quoteMode.value = props.batchShipping ? 'shipping-only' : 'single'
  manualCost.value = ''; manualWeightGrams.value = ''; manualQueried.value = false; manualPanelError.value = ''
  shippingNote.value = ''
  quoteMatrixMode.value = 'template'
  customQuoteQuantity.value = 3
  selectedQuoteRegions.value = {}
  products.value = [emptyQuotationProduct()]
  bundleItems.value = [bundleItemFromRecord()]
  commonQuoteRows.value = []
  templateQuoteRows.value = []
  activeTemplateSnapshot.value = null
  restoredCommonSelections.value = []
  restoredTemplateSelections.value = []
  restoredSelectionVersion.value += 1
  showSaveValidation.value = false
  queryValidationFields.value = []
  draftRestored.value = false
  logisticsLoadState.value = 'idle'
  await establishDraftBaseline('idle')
}
async function initializeQuotationWorkspace() {
  draftStatus.value = 'loading'
  draftError.value = ''
  try {
    await loadQuotationWorkspaceConfiguration()
    applyLiveFinance()
    readiness.value = await loadQuotationReadiness()
    if (props.batchCapture) {
      await resetLocalDraft()
      skuSearch.value = props.batchInitialSku || ''
      batchReady.value = true
      return
    }
    const reissueId = !reissueHandled && typeof route.query.reissue === 'string' ? route.query.reissue : ''
    const sourceRecord = reissueId ? await loadRecord(reissueId) : null
    if (reissueId && !sourceRecord) throw new Error('原报价不存在或无权读取，请返回报价记录重新选择')
    const restored = await loadAndRestoreDraft()
    const updateRecovery = currentAuthUser.value.id ? readQuotationUpdateRecovery<UpdateRecovery>(recoveryScope()) : null
    if (updateRecovery) { await restoreUpdateRecovery(updateRecovery); return }
    if (sourceRecord) {
      pendingReissue.value = sourceRecord
      if (!restored.exists) await applyReissue()
    }
    const requestedSku = String(route.query.sku || '').trim()
    if (requestedSku && !restored.exists) { skuSearch.value = requestedSku; markDraftDirty() }
    if (route.query.mode === 'shipping-only' && !restored.exists && !sourceRecord && !requestedSku) changeQuoteMode('shipping-only')
  } catch (error) {
    draftInitializationFailed.value = true
    draftStatus.value = 'error'
    draftError.value = error instanceof Error ? error.message : '报价工作区读取失败'
    throw error
  }
}
async function retryDraftInitialization() {
  try { await initializeQuotationWorkspace() }
  catch { toast('报价工作区读取失败，请检查网络后重试') }
}
async function clearDraft() {
  if (clearingDraft.value || savingQuotation.value) return
  const source = draftSource.value
  if (source && !window.confirm(`放弃编辑并永久取消报价 ${source.no}？原单和草稿将永久删除，无法恢复。`)) return
  clearingDraft.value = true
  try {
    if (source) {
      window.clearTimeout(draftTimer)
      await draftSavePromise?.catch(() => undefined)
      draftReady.value = false
      try { await cancelQuotation(source.id, source.version, draftVersion.value) }
      catch (error) { draftReady.value = true; toast(error instanceof Error ? error.message : '取消失败，请重试'); return }
    }
    draftVersion.value = -1
    draftUpdatedAt.value = ''
    await resetLocalDraft()
    toast('已清空当前内容，可以开始新的报价')
    if (source) {
      void refreshReviewNotifications()
      await router.replace('/quotation')
    }
  } finally { clearingDraft.value = false }
}
async function reloadServerDraftAfterConflict() {
  if (!draftSource.value) return
  if (resolvingDraftConflict.value) return
  resolvingDraftConflict.value = true
  window.clearTimeout(draftTimer)
  try {
    await draftSavePromise?.catch(() => undefined)
    const signature = draftSignature()
    const state = await loadQuotationDraft()
    if (props.resumeQuoteId && state.sourceQuote && state.sourceQuote.id !== props.resumeQuoteId) throw new Error('撤回草稿已关联另一条报价，当前输入已保留，请从小铃铛重新选择')
    if (signature !== draftSignature()) throw new Error('读取期间内容已修改，已保留当前输入，请重新选择')
    draftReady.value = false
    draftSource.value = state.sourceQuote
    draftVersion.value = state.sourceQuote ? state.version : -1
    draftUpdatedAt.value = state.sourceQuote ? state.updatedAt || '' : ''
    if (state.sourceQuote && state.payload) await applyDraftPayload(state.payload, undefined, { restoreQuotation: true })
    else await resetLocalDraft()
    await establishDraftBaseline(state.sourceQuote && state.exists ? 'saved' : 'idle')
    showDraftConflictDialog.value = false
    toast(state.sourceQuote ? '已加载服务器上的最新草稿' : '撤回编辑已结束，可以开始新的报价')
  } catch (error) {
    draftStatus.value = 'conflict'
    toast(error instanceof Error ? error.message : '草稿读取失败，请重试')
    throw error
  } finally { resolvingDraftConflict.value = false; draftReady.value = true }
}
async function overwriteServerDraftAfterConflict() {
  if (!draftSource.value) return
  if (resolvingDraftConflict.value) throw new Error('正在处理草稿，请稍候')
  resolvingDraftConflict.value = true
  window.clearTimeout(draftTimer)
  try {
    await draftSavePromise?.catch(() => undefined)
    const payload = draftPayload()
    const signature = JSON.stringify(payload)
    const latest = await loadQuotationDraft()
    if (latest.sourceQuote?.id !== draftSource.value?.id) throw new Error('草稿关联已变化，请加载服务器草稿；不能覆盖另一份撤回报价')
    const saved = await saveQuotationDraft(payload, latest.version, draftSource.value?.id)
    draftVersion.value = saved.version
    draftUpdatedAt.value = saved.updatedAt || ''
    lastSavedDraftSignature = signature
    draftDirty = draftSignature() !== signature
    draftStatus.value = 'saved'
    showDraftConflictDialog.value = false
    toast('已用当前内容覆盖服务器草稿')
  } catch (error) {
    draftStatus.value = 'conflict'
    toast(error instanceof Error ? error.message : '草稿保存失败，请重试')
    throw error
  } finally { resolvingDraftConflict.value = false }
  if (draftDirty) await flushDraft()
}
function beforeWindowUnload(event: BeforeUnloadEvent) {
  if (quotationRecoveryState.prepared) return
  if (!draftSource.value && !draftDirty) return
  if (!draftDirty && draftStatus.value !== 'error' && draftStatus.value !== 'conflict') return
  event.preventDefault()
  event.returnValue = ''
}
watch(draftSignature, signature => markDraftDirty(signature))
onMounted(async () => {
  if (!props.batchCapture) {
    const owner = currentAuthUser.value.id
    watch(() => fobActive.value || typeof route.query.fobCorrection === 'string', separateWorkspace => {
      stopUpdateRecovery?.(); stopUpdateRecovery = undefined
      if (!separateWorkspace) stopUpdateRecovery = registerQuotationUpdateRecovery({ scope: () => {
        if (currentAuthUser.value.id !== owner) throw new Error('登录账号已变化，请确认账号后操作')
        return recoveryScope()
      }, capture: captureUpdateRecovery })
    }, { immediate: true, flush: 'sync' })
  }
  window.addEventListener(FINANCE_COUNTRY_SETTINGS_UPDATED_EVENT, refreshFinanceCountrySettings)
  window.addEventListener(WOMENS_PRICING_UPDATED, onWomensPricingUpdated)
  window.addEventListener(FINANCE_TAX_SETTINGS_UPDATED_EVENT, refreshFinanceTaxSettings)
  window.addEventListener(FINANCE_SURCHARGE_SETTINGS_UPDATED_EVENT, refreshFinanceTaxSettings)
  window.addEventListener(CUSTOMER_OPERATION_FEES_UPDATED, refreshFinanceTaxSettings)
  window.addEventListener('storage', refreshFinanceCountrySettings)
  window.addEventListener('storage', refreshFinanceTaxSettings)
  window.addEventListener('beforeunload', beforeWindowUnload)
  try { await initializeQuotationWorkspace() }
  catch { toast('报价工作区读取失败，请检查网络后重试') }
  if (viewDisposed) return
  stopLiveSync = startQuotationSync(async signal => {
    if (fobActive.value || typeof route.query.fobCorrection === 'string') {
      await checkFobFinanceVersion(signal)
      syncError.value = ''
      return
    }
    if (quotationRecoveryState.busy || recoveryRestoring.value || recoveryPending.value || batchCalculationActive || !draftReady.value || reissueBusy.value || syncRefreshing.value || savingQuotation.value || retryingSavePreparation.value || productQueryBusy.value || logisticsLoadState.value === 'loading') return
    await checkLiveVersions(signal)
    if (!signal.aborted && !activePurchaseSkus().length && syncPending.value) {
      await reloadLiveConfiguration(); syncPending.value = ''
    }
  }, error => { syncError.value = error instanceof Error ? error.message : '暂时无法核验最新资料，请重试' })
})
onBeforeUnmount(() => {
  stopUpdateRecovery?.()
  viewDisposed = true
  window.removeEventListener(FINANCE_COUNTRY_SETTINGS_UPDATED_EVENT, refreshFinanceCountrySettings)
  window.removeEventListener(WOMENS_PRICING_UPDATED, onWomensPricingUpdated)
  window.removeEventListener(FINANCE_TAX_SETTINGS_UPDATED_EVENT, refreshFinanceTaxSettings)
  window.removeEventListener(FINANCE_SURCHARGE_SETTINGS_UPDATED_EVENT, refreshFinanceTaxSettings)
  window.removeEventListener(CUSTOMER_OPERATION_FEES_UPDATED, refreshFinanceTaxSettings)
  window.removeEventListener('storage', refreshFinanceCountrySettings)
  window.removeEventListener('storage', refreshFinanceTaxSettings)
  stopLiveSync?.()
  productQueryAbort?.abort()
  productQueryGeneration++
  window.removeEventListener('beforeunload', beforeWindowUnload)
  window.clearTimeout(draftTimer)
  resetCountryLoads()
  logisticsRequest?.abort()
})
onBeforeRouteLeave(async () => {
  if (props.batchCapture) return true
  window.clearTimeout(draftTimer)
  if (!draftSource.value) {
    if (!draftDirty) return true
    showDraftLeaveDialog.value = true
    return await new Promise<boolean>(resolve => { leaveDecision = resolve })
  }
  if (!draftDirty && !['error', 'conflict'].includes(draftStatus.value)) return true
  if (draftInitializationFailed.value || (draftStatus.value === 'error' && !draftDirty)) {
    showDraftConflictDialog.value = false
    showDraftLeaveDialog.value = true
    return await new Promise<boolean>(resolve => { leaveDecision = resolve })
  }
  try { await flushDraft(); return true }
  catch {
    showDraftConflictDialog.value = false
    showDraftLeaveDialog.value = true
    return await new Promise<boolean>(resolve => { leaveDecision = resolve })
  }
})
async function retryLeaveAfterDraftFailure() {
  if (!draftSource.value) return
  try {
    if (draftInitializationFailed.value) await initializeQuotationWorkspace()
    else if (draftStatus.value === 'conflict') await overwriteServerDraftAfterConflict()
    else await flushDraft()
    showDraftLeaveDialog.value = false
    leaveDecision?.(true); leaveDecision = null
  } catch { /* keep the dialog open and preserve the form */ }
}
function discardUnsavedAndLeave() {
  window.clearTimeout(draftTimer)
  draftDirty = false
  showDraftLeaveDialog.value = false
  leaveDecision?.(true); leaveDecision = null
}
function cancelLeave() {
  showDraftLeaveDialog.value = false
  leaveDecision?.(false); leaveDecision = null
  if (draftStatus.value === 'conflict') showDraftConflictDialog.value = true
}
function matchedLogistics(p: Product, country = p.country, region = quoteRegionForCountry(country), fallbackQuantities: readonly number[] = [], excludeKeys: ReadonlySet<string> = new Set(), scopeRules: readonly LogisticsRule[] = logisticsRules) {
  const allowed = financeAllowedChannelKeys(financePolicies.value, p.logisticsAttribute, country)
  return scopeRules.flatMap(rule => {
    const relations = rule.relations.filter(relation => allowed.has(financeChannelKey(rule.id, relation)) && !excludeKeys.has(financeChannelKey(rule.id, relation)))
    if (!relations.length || rule.status !== '启用') return []
    let result = calculateLogisticsFee(
      rule,
      country,
      isBundleQuotation(quoteMode.value) ? chargeWeight(p) : singleActualWeight(p),
      [p.logisticsAttribute],
      undefined,
      region,
    )
    if (!result) {
      for (const quantity of fallbackQuantities) {
        result = calculateLogisticsFee(rule, country, isBundleQuotation(quoteMode.value) ? bundleGoodsWeight(quantity) : singleActualWeight(p, quantity), [p.logisticsAttribute], undefined, region)
        if (result) break
      }
    }
    if (!result) return []
    return relations.map(relation => ({
      channelKey: financeChannelKey(rule.id, relation),
      ruleId: rule.id,
      rule: rule.name,
      carrier: relation.carrier,
      channel: relation.channel,
      channelCode: relation.channelCode,
      freight: Number(result.total.toFixed(2)),
      baseFee: Number(result.base.toFixed(2)),
      registrationFee: result.price.registrationFee,
      priceRegion: result.price.zoneName || '',
      minChargeWeightKg: result.minChargeWeightKg,
      eta: formatLogisticsEta(result.price),
      weightRange: `${displayGrams(result.price.weightFromKg)}～${displayGrams(result.price.weightToKg)} g`,
    }))
  }).sort((a, b) => a.freight - b.freight)
}
function quantityCostBreakdown(p: Product, ruleName: string, quantity: number, country = p.country, provider = '', region = quoteRegionForCountry(country), channelKey = '') {
  if (womensPricingBlock.value || specialPackagingError.value || purchaseTaxBlockReason.value || (manualMode.value && (!manualQueried.value || !manualPricing.value))) return null
  const rule = logisticsRuleForChannel(ruleName, channelKey)
  if (!rule) return null
  const normalizedQuantity = normalizedBundleSets(quantity)
  const weightKg = isBundleQuotation(quoteMode.value)
    ? bundleGoodsWeight(normalizedQuantity)
    : singleActualWeight(p, normalizedQuantity)
    const result = calculateLogisticsFee(rule, country, weightKg, [p.logisticsAttribute], undefined, region)
  if (!result) return null
  const freight = Number(result.total.toFixed(2))
  let cost: number
  if (manualMode.value) {
    cost = sumDecimal(manualQuantity(manualPricing.value!, normalizedQuantity).costCny, freight)
  } else if (isBundleQuotation(quoteMode.value)) {
    cost = sumDecimal(bundlePurchaseCost(normalizedQuantity), bundleDomesticFreight(normalizedQuantity), freight)
  } else {
    const record = findPurchaseProduct(purchaseRecords.value, p.sku)
    const purchasePrice = record ? purchasePriceForMonthlySales(record, p.purchaseInvoiceTaxApplied) : p.purchase
    cost = sumDecimal(productDecimal(sumDecimal(purchasePrice, p.purchaseFreightPerUnit), normalizedQuantity), freight)
  }
  const baseQuoteCny = productDecimal(cost, selectedGradeCoefficient(cost))
  // Freight minimums do not increase the actual parcel weight used by customs rules.
  const tax = taxResult(country, provider, baseQuoteCny, ruleName, channelKey, weightKg, normalizedQuantity)
  const quoteCny = quoteCnyFromUsd(tax.totalUsd, exchange.value.usd)
  return { freight, cost, quoteCny, profit: baseQuoteCny - cost, quoteUsd: tax.totalUsd, tax }
}
function quoteSheetPrice(p: Product, row: QuoteSheetSourceRow, quantity: number, allowedKeys?: ReadonlySet<string>) {
  if (row.available === false || logisticsLoadState.value !== 'ready' || !financeSettingsAreHydrated()) return null
  const rule = logisticsRuleForChannel(row.rule, row.channelKey || '')
  const relation = rule?.relations.find(relation => financeChannelKey(rule.id, relation) === row.channelKey)
  if (!rule || rule.status !== '启用' || !relation || !(allowedKeys ? allowedKeys.has(financeChannelKey(rule.id, relation)) : financeAllowsLogisticsChannel(financePolicies.value, p.logisticsAttribute, row.country, rule.id, relation))) return null
  const result = quantityCostBreakdown(p, row.rule, quantity, row.country, row.carrier, row.quoteRegion || '', row.channelKey)
  return result?.tax.configured ? result.quoteUsd : null
}
function bestLogisticsOption(p: Product, country = p.country) {
  const rows = isAustraliaQuoteCountry(country) ? excelQuoteRows(p, country) : expandedCountryQuoteRows(p, country)
  return rows.map(row => ({ ...row, finalQuoteCny: quantityCostBreakdown(p, row.rule, isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity), country, row.carrier, row.quoteRegion || '', row.channelKey)?.quoteCny ?? Infinity }))
    .filter(row => Number.isFinite(row.finalQuoteCny)).sort((a, b) => a.finalQuoteCny - b.finalQuoteCny || a.freight - b.freight)[0]
}
function excelQuoteRows(p: Product, country = p.country, region = quoteRegionForCountry(country), candidates?: ReturnType<typeof matchedLogistics>): QuotationMatrixRow[] {
  if (purchaseTaxBlockReason.value) return []
  const quantity = Math.max(1, customQuoteQuantity.value || 1)
  const currentQuantity = isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)
  return (candidates || matchedLogistics(p, country, region)).map(option => {
    const costs = new Map<number, ReturnType<typeof quantityCostBreakdown>>()
    const costFor = (count: number) => {
      if (!costs.has(count)) costs.set(count, quantityCostBreakdown(p, option.rule, count, country, option.carrier, region, option.channelKey))
      return costs.get(count)!
    }
    const quote1 = costFor(1)
    const quote2 = costFor(2)
    const quote3 = costFor(3)
    const custom = costFor(quantity)
    const current = currentQuantity === 1
      ? quote1
      : currentQuantity === 2
        ? quote2
        : currentQuantity === 3
          ? quote3
          : currentQuantity === quantity
            ? custom
            : costFor(currentQuantity)
    const tax = custom?.tax || quote1?.tax || quote2?.tax || quote3?.tax || taxResult(country, option.carrier, 0, option.rule, option.channelKey, undefined, customQuoteQuantity.value)
    const row: QuotationMatrixRow = {
        ...option,
        deliveryModes: financeIsraelDeliveryModes(financePolicies.value, country, option.channelKey),
        quantityMessages: Object.fromEntries([...new Set([1,2,3,quantity])].flatMap(count => {
          const result = costFor(count)
          if (result?.tax.configured) return []
          return [[String(count), result ? result.tax.label || '税费与附加费配置待补齐'
            : missingQuantityReason(p, option.rule, option.channelKey, country, region, count)]]
        })),
        country,
        quoteRegion: region || undefined,
        transport: option.channel || option.rule,
        // “采用”切换的是当前报价数量对应的路线，不能把自定义数量的运费带回主报价。
        freight: option.freight,
        totalCostCny: custom?.cost ?? 0,
        profitCny: custom?.profit ?? 0,
        quoteCny: custom?.quoteCny ?? 0,
        quote1: quote1?.tax.configured ? quote1.quoteUsd : null,
        quote2: quote2?.tax.configured ? quote2.quoteUsd : null,
        quote3: quote3?.tax.configured ? quote3.quoteUsd : null,
        quoteCustom: custom?.tax.configured ? custom.quoteUsd : null,
        taxIncluded: tax.included,
        taxConfigured: tax.configured,
        taxRatePercent: tax.ratePercent,
        countryFixedTaxUsd: tax.fixedFeeUsd,
        taxFeeMode: tax.feeMode,
        taxCalculations: Object.fromEntries([...new Set([1, 2, 3, quantity])].flatMap(count => { const calculation = costFor(count)?.tax.calculation; return calculation ? [[String(count), calculation]] : [] })),
        taxLabel: tax.label,
        surchargeEnabled: tax.surchargeEnabled,
        surchargeConfigured: tax.surchargeConfigured,
        surchargeExempt: tax.surchargeExempt,
        surchargeUsd: tax.surchargeUsd,
        surchargeLabel: tax.surchargeLabel,
        tax1Usd: quote1?.tax.taxUsd ?? null,
        tax2Usd: quote2?.tax.taxUsd ?? null,
        tax3Usd: quote3?.tax.taxUsd ?? null,
        taxCustomUsd: custom?.tax.taxUsd ?? null,
      }
    return { row, sortQuote: current?.quoteUsd ?? Number.POSITIVE_INFINITY }
  }).sort((a, b) => a.sortQuote - b.sortQuote || a.row.freight - b.row.freight)
    .map(item => item.row)
}
const countryChannelCount = createCountryQuotationCache(country => {
  void logisticsRevision.value
  countryRulesGeneration.read(country)
  const p = products.value[0]
  if (!p) return 0
  const regions = logisticsQuoteRegions(country)
  return new Set((regions.length ? regions : ['']).flatMap(region =>
    matchedLogistics(p, country, region).map(row => row.channelKey))).size
})
const countryQuoteRows = createCountryQuotationCache(country => {
  void logisticsRevision.value
  countryRulesGeneration.read(country)
  const p = products.value[0]
  return p ? (isAustraliaQuoteCountry(country) ? excelQuoteRows(p, country) : allRegionalQuoteRows(country)) : []
})
const regionalQuoteRows = createCountryQuotationCache(key => {
  void logisticsRevision.value
  const [country, region] = JSON.parse(key) as [string, string]
  countryRulesGeneration.read(country)
  const p = products.value[0]
  return p ? excelQuoteRows(p, country, region) : []
})
function expandedCountryQuoteRows(p: Product, country: string) {
  const regions = logisticsQuoteRegions(country)
  const rows = regions.length ? regions.flatMap(region => regionalQuoteRows(JSON.stringify([country, region]))) : excelQuoteRows(p, country, '')
  if (isAustraliaQuoteCountry(country)) return rows.sort((a, b) => (a.quote1 ?? Infinity) - (b.quote1 ?? Infinity))
  return rows.sort((a, b) => a.carrier.localeCompare(b.carrier, 'zh-CN') || a.transport.localeCompare(b.transport, 'zh-CN')
    || (a.quoteRegion || '').localeCompare(b.quoteRegion || '', 'zh-CN', { numeric: true }))
}
const allRegionalQuoteRows = createCountryQuotationCache(country => {
  void logisticsRevision.value
  countryRulesGeneration.read(country)
  const p = products.value[0]
  return p ? expandedCountryQuoteRows(p, country) : []
})
function activeRegionalQuoteRows(country: string) {
  return allRegionalQuoteRows(country)
}
function quotationCountries(p: Product): QuotationCountrySummary[] {
  const settingMap = new Map(financeCountrySettings.value.map(option => [option.country, option]))
  return countriesAvailableForCategory(p.logisticsAttribute).map(country => {
    const name = country.name
    const option = settingMap.get(name)
    const common = option?.enabled && option.stage === 'common'
    // 国家选择器只需要显示可用渠道数量，不应为全球每个国家预先计算四档完整报价。
    // 用户真正选择/打开某个国家时，再由矩阵按需调用 excelQuoteRows。
    const channelsLoaded = ['ready', 'empty'].includes(logisticsLoadState.value) && loadedQuoteCountries.value.includes(name)
    const channelCount = channelsLoaded ? countryChannelCount(name) : 0
    return {
      name,
      code: String(country.code || logisticsCountries.find(item => item.name === name)?.code || '').toUpperCase(),
      channelCount,
      channelsLoaded,
      lowestQuote: null,
      grouped: true,
      stage: common ? 'common' as const : 'rare' as const,
      continent: option?.continent || inferCountryContinent(country.code),
      sortOrder: common ? option.sortOrder : 1000,
      quoteRegions: isAustraliaQuoteCountry(name) && logisticsQuoteRegions(name).length ? logisticsQuoteRegions(name) : undefined,
      selectedQuoteRegion: quoteRegionForCountry(name) || undefined,
    }
  }).sort((a, b) => Number(a.stage !== 'common') - Number(b.stage !== 'common') || a.sortOrder - b.sortOrder || a.name.localeCompare(b.name, 'zh-CN'))
}
function quoteMatrixContextKey(p: Product) {
  const bundleKey = isBundleQuotation(quoteMode.value)
    ? bundleItems.value.map(item => `${item.sku}:${item.quantityPerSet}:${item.customWeightKg ?? item.weightKg}:${item.purchaseTier}`).join('|')
    : `${p.sku}:${chargeWeight(p)}`
  const priceInputs = {
    manualPricing: manualPricing.value, manualQueried: manualQueried.value,
    customerOperation: customerOperation.value,
    purchaseIssues: purchaseIssues.value,
    tax: financeTaxSettings.value, surcharge: financeSurchargeSettings.value, policies: financePolicies.value,
    quantity: p.quantity, customQuantity: customQuoteQuantity.value,
    purchase: p.purchase, freight: p.purchaseFreightPerUnit, invoiceTax: p.purchaseInvoiceTaxApplied,
    commissionThreshold: commissionThreshold.value, specialPackagingGrams: specialPackagingGrams.value,
    womensPricing: isWomensQuotation(quoteMode.value) ? womensPricing.value : undefined, monthlySales: monthlySalesEstimate.value, coefficient: selectedGradeCoefficient(), exchange: exchange.value.usd, eurUsd: exchange.value.eurUsd,
    purchaseCost: isBundleQuotation(quoteMode.value) ? bundlePurchaseCost(1)
      : purchaseRecords.value.map(record => purchasePriceForMonthlySales(record, p.purchaseInvoiceTaxApplied)),
    bundleFreight: bundleDomesticFreight(1),
  }
  return `${quoteMode.value}|${bundleKey}|${p.logisticsAttribute}|${logisticsRevision.value}|${logisticsRulesGeneration.value}|${JSON.stringify(selectedQuoteRegions.value)}|${JSON.stringify(priceInputs)}`
}
// 报价国家和渠道矩阵计算量很大。通过稳定的 computed/函数引用传给三个矩阵，
// 避免客户名称等无关表单字段每输入一个字符就重算全部国家、渠道和四档报价。
const activeQuotationCountries = computed(() => {
  void logisticsRevision.value
  void logisticsRulesGeneration.value
  const p = products.value[0]
  return p ? quotationCountries(p) : []
})
const activeQuoteMatrixContextKey = computed(() => {
  const p = products.value[0]
  return p ? quoteMatrixContextKey(p) : ''
})
// Repricing invalidates prices, but local photos belong to the current account/product selection.
const quoteSheetResetKey = computed(() => JSON.stringify([currentAuthUser.value.id, quotationInputMode(quoteMode.value), activePurchaseSkus()]))
const activeCommonCountryCount = computed(() => activeQuotationCountries.value.filter(country => country.stage === 'common').length)
async function searchChannelCountries(query: string): Promise<string[]> {
  const countries = activeQuotationCountries.value
  const attribute = products.value[0].logisticsAttribute
  const result = await loadPublishedLogisticsRuleCatalog([attribute], countries.map(country => country.name), { apply: false })
  const matching = result.rules.filter(rule => rule.status === '启用').map(rule => ({
    prices: rule.prices,
    keys: rule.relations.filter(relation => [rule.name, relation.carrier, relation.channel, relation.channelCode].some(value => value?.toLowerCase().includes(query)))
      .map(relation => financeChannelKey(rule.id, relation)),
  })).filter(rule => rule.keys.length)
  return countries.filter(country => {
    const allowed = financeAuthorizedChannelKeys(financePolicies.value, attribute, country.name)
    return matching.some(rule => rule.keys.some(key => allowed.has(key))
      && rule.prices.some(price => price.areaName === country.name || price.countryCode.toUpperCase() === country.code.toUpperCase()))
  }).map(country => country.name)
}
function activeQuoteRowsForCountry(country: string, region?: string) {
  return region === undefined ? countryQuoteRows(country) : regionalQuoteRows(JSON.stringify([country, region]))
}
const commonComparisonQuantities = ref([1, 2, 3])
// Cache by country/region, never by quantity combinations. Existing valid rows
// retain their prices; only previously unmatched channels need fallback checks.
const comparisonCountryRows = createCountryQuotationCache(key => {
  const [country, region] = JSON.parse(key) as [string, string | null]
  countryRulesGeneration.read(country)
  void logisticsRevision.value
  const product = products.value[0]
  if (!product || logisticsLoadState.value !== 'ready' || purchaseTaxBlockReason.value) return []
  const base = activeQuoteRowsForCountry(country, region ?? undefined)
  const regions = logisticsQuoteRegions(country)
  const scopes = region != null ? [region] : isAustraliaQuoteCountry(country) ? [quoteRegionForCountry(country)] : regions.length ? regions : ['']
  const extra = scopes.flatMap(scope => {
    const known = new Set(base.filter(row => (row.quoteRegion || '') === scope).map(row => row.channelKey))
    const candidates = matchedLogistics(product, country, scope, commonComparisonQuantities.value, known)
    return candidates.length ? excelQuoteRows(product, country, scope, candidates) : []
  })
  return extra.length ? [...base, ...extra] : base
})
function activeComparisonRowsForCountry(country: string, region?: string) {
  return comparisonCountryRows(JSON.stringify([country, region ?? null]))
}
function resolveComparisonSelection(row: QuotationMatrixRow, quantities: readonly number[]) {
  const product = products.value[0]
  const rule = logisticsRuleForChannel(row.rule, row.channelKey)
  if (!product || !rule || logisticsLoadState.value !== 'ready') return undefined
  const candidates = matchedLogistics(product, row.country, row.quoteRegion || '', quantities, new Set(), [rule]).filter(candidate => candidate.channelKey === row.channelKey)
  return candidates.length ? excelQuoteRows(product, row.country, row.quoteRegion || '', candidates)[0] : undefined
}
// Eligibility is identical to financeAllowsLogisticsChannel, but a country's
// catalogue is scanned once per policy/rule revision instead of once per cell.
const activeQuantityAllowedKeys = createCountryQuotationCache(country => {
  void logisticsRevision.value
  countryRulesGeneration.read(country)
  const product = products.value[0]
  return product ? financeAllowedChannelKeys(financePolicies.value, product.logisticsAttribute, country) : new Set<string>()
})
function calculateComparisonQuantityPrice(row: QuoteSheetSourceRow, quantity: number) {
  const product = products.value[0]
  return product ? quoteSheetPrice(product, row, quantity, activeQuantityAllowedKeys(row.country)) : null
}
function updateCommonQuotes(rows: QuotationMatrixRow[]) {
  modeSelections.value.common = selectionFromRows(rows)
  if (matrixRowsSignature(commonQuoteRows.value) === matrixRowsSignature(rows)) return
  commonQuoteRows.value = rows
}
function updateTemplateQuotes(rows: QuotationMatrixRow[]) {
  modeSelections.value.template = selectionFromRows(rows)
  if (matrixRowsSignature(templateQuoteRows.value) === matrixRowsSignature(rows)) return
  templateQuoteRows.value = rows
}
function updateActiveTemplate(template: { id: string; name: string } | null) {
  activeTemplateSnapshot.value = template
}
const activeMatrixRows = computed(() => quoteMatrixMode.value === 'template'
    ? templateQuoteRows.value
    : [])
/* Legacy single-route snapshot retained for reference only; common quotations now use commonQuoteRows. */
function commonSavedQuoteRow(p: Product): QuotationMatrixRow | null {
  if (!p.country || !p.rule || !p.channel) return null
  const exact = excelQuoteRows(p, p.country).find(row => (p.selectedChannelKey ? row.channelKey === p.selectedChannelKey : row.rule === p.rule && row.carrier === p.channel))
  if (exact) return exact

  // 兼容已采用渠道在财务配置刷新后暂时不再出现在矩阵中的情况：
  // 保存当次页面仍可确认的主渠道快照，而不是让整张报价单丢失方案明细。
  const rule = logisticsRules.find(item => item.name === p.rule)
  const relation = rule?.relations.find(item => item.carrier === p.channel)
  const quantity = Math.max(1, customQuoteQuantity.value || 1)
  const quote1 = quantityCostBreakdown(p, p.rule, 1, p.country, p.channel)
  const quote2 = quantityCostBreakdown(p, p.rule, 2, p.country, p.channel)
  const quote3 = quantityCostBreakdown(p, p.rule, 3, p.country, p.channel)
  const custom = quantityCostBreakdown(p, p.rule, quantity, p.country, p.channel)
  const tax = custom?.tax || taxResult(p.country, p.channel, salePrice(p), p.rule, p.selectedChannelKey, chargeWeight(p), isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity))
  return {
    country: p.country,
    channelKey: rule && relation ? financeChannelKey(rule.id, relation) : `${p.rule}::${p.channel}`,
    ruleId: rule?.id || 0,
    channelCode: relation?.channelCode || '',
    rule: p.rule,
    carrier: p.channel,
    transport: relation?.channel || p.rule,
    eta: '—',
    freight: Number(p.freight || 0),
    totalCostCny: custom?.cost ?? totalCost(p),
    profitCny: custom?.profit ?? estimatedProfit(p),
    quoteCny: custom?.quoteCny ?? finalSalePrice(p),
    quote1: quote1?.tax.configured ? quote1.quoteUsd : null,
    quote2: quote2?.tax.configured ? quote2.quoteUsd : null,
    quote3: quote3?.tax.configured ? quote3.quoteUsd : null,
    quoteCustom: custom?.quoteUsd ?? taxResult(p.country, p.channel, salePrice(p), p.rule, p.selectedChannelKey, chargeWeight(p), isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)).totalUsd,
    taxIncluded: tax.included,
    taxConfigured: tax.configured,
    taxRatePercent: tax.ratePercent,
    countryFixedTaxUsd: tax.fixedFeeUsd,
    taxFeeMode: tax.feeMode,
    taxLabel: tax.label,
        surchargeEnabled: tax.surchargeEnabled,
        surchargeConfigured: tax.surchargeConfigured,
        surchargeExempt: tax.surchargeExempt,
        surchargeUsd: tax.surchargeUsd,
        surchargeLabel: tax.surchargeLabel,
    tax1Usd: quote1?.tax.taxUsd ?? null,
    tax2Usd: quote2?.tax.taxUsd ?? null,
    tax3Usd: quote3?.tax.taxUsd ?? null,
    taxCustomUsd: custom?.tax.taxUsd ?? null,
  }
}
void commonSavedQuoteRow
const savedQuoteRows = computed(() => {
  const p = products.value[0]
  if (!p || purchaseTaxBlockReason.value) return []
  if (quoteMatrixMode.value !== 'common') return activeMatrixRows.value
  return commonQuoteRows.value
})
// Additional countries/templates can finish after the initial automatic choice found
// no route. Repair only that empty choice, using the active, verified selection.
// Never serialize a record here or replace an existing/manual primary channel.
function syncMissingPrimaryChannel() {
  const p = products.value[0]
  if (!p || (p.country && p.rule)) return
  if (!draftReady.value || draftNeedsQuery.value || fobActive.value || !quotationHasInputs()
    || productQueryBusy.value || syncRefreshing.value || syncPending.value || syncError.value
    || recoveryRestoring.value || recoveryPending.value || savingQuotation.value
    || logisticsLoadState.value !== 'ready' || logisticsRebuilding.value
    || countryLoads.value || countryLoadError.value || !financeSettingsAreHydrated()
    || purchaseTaxBlockReason.value || specialPackagingError.value || commissionError.value) return
  const selectionState = quoteMatrixMode.value === 'template' ? templateSelectionState.value : commonSelectionState.value
  if (selectionState !== 'ready') return
  const quantity = isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)
  for (const row of savedQuoteRows.value) {
    if (row.available === false || row.quote1 == null || !Number.isFinite(row.quote1) || !row.taxConfigured
      || !row.country || !row.rule || !row.carrier || !row.channelKey
      || !financeAllowedChannelKeys(financePolicies.value, p.logisticsAttribute, row.country).has(row.channelKey)) continue
    const current = quantityCostBreakdown(p, row.rule, quantity, row.country, row.carrier, row.quoteRegion || '', row.channelKey)
    if (!current?.tax.configured || !Number.isFinite(current.quoteUsd)) continue
    selectedQuoteRegions.value[row.country] = row.quoteRegion || ''
    p.country = row.country
    p.channel = row.carrier
    p.rule = row.rule
    p.selectedChannelKey = row.channelKey
    p.freight = current.freight
    p.manualFreight = false
    p.status = '已从报价清单补齐首选渠道'
    return
  }
}
watchEffect(syncMissingPrimaryChannel, { flush: 'post' })

function removePreviewRow(key: string) {
  if (savingQuotation.value || retryingSavePreparation.value) return
  const row = savedQuoteRows.value.find(row => quoteSheetRowKey(row) === key)
  if (!row) return
  const matrix = quoteMatrixMode.value === 'common' ? commonMatrix.value
    : templateWorkbench.value
  matrix?.removeSelection(row)
}
const matrixModeLabel = computed(() => quoteMatrixMode.value === 'common'
  ? '快速报价'
  : activeTemplateSnapshot.value?.name
      ? `我的报价模板 · ${activeTemplateSnapshot.value.name}`
      : '我的报价模板')
const showSaveValidation = ref(false)
const saveValidationIssues = computed(() => {
  const p = products.value[0]
  const issues: Array<{ key: string; label: string; message: string }> = []
  if (shippingNoteError.value) issues.push({ key: 'shippingNote', label: '备注信息', message: shippingNoteError.value })
  if (purchaseTaxBlockReason.value) issues.push({ key: 'sku', label: '采购数据', message: purchaseTaxBlockReason.value })
  if (isSingleQuotation(quoteMode.value) && (purchaseQueryError.value || (p?.sku && skuSearch.value.trim().toUpperCase().replace(/\s+/g, '') !== p.sku))) issues.push({ key: 'sku', label: '商品 SKU', message: purchaseQueryError.value || 'SKU 已改变，请重新查询商品后保存' })
  if (syncPending.value || syncError.value || syncRefreshing.value || productQueryBusy.value) issues.push({ key: 'liveData', label: '资料同步', message: syncPending.value ? `${syncPending.value}；请核对并更新报价` : syncError.value || '最新资料正在读取，请稍候' })
  if (draftInitializationFailed.value) issues.push({ key: 'workspaceInitialization', label: '报价工作区', message: draftError.value || '报价工作区读取失败，请查看顶部错误提示' })
  else if (!financeSettingsAreHydrated()) issues.push({ key: 'financeSettings', label: '财务设置', message: financeSettingsAreLoading() ? '财务设置正在读取，请稍候' : financeSettingsLoadError() ? `财务设置读取失败：${financeSettingsLoadError()}；请重试读取` : '财务设置尚未完整加载，请重试读取后保存' })
  const labels: Record<string, string> = { customerName:'客户名称', quoteMode:'报价模式', sku:'商品 SKU', productCategory:'产品品类', logisticsAttribute:'物流属性', customerGrade:'客户等级', monthlySalesEstimate:'采购阶梯', commissionThreshold:'佣金阈值' }
  conditionIssues({ includeSku: false, includeCategory: true }).forEach(issue => issues.push({ ...issue, label: labels[issue.key] || issue.key }))
  const hasSku = quotationHasInputs()
  if (manualMode.value && !hasSku) issues.push({ key:'manualPricing', label:'手填条件', message:manualInputError.value || '条件已变更，请重新查询后保存' })
  if (!manualMode.value && !hasSku) issues.push({ key:'sku', label:isBundleQuotation(quoteMode.value) ? '组合商品' : '商品 SKU', message:isBundleQuotation(quoteMode.value) ? '请查询有效 SKU，每套合计至少 2 件；同款成套只需一行 SKU，将单套数量设为 2 或以上' : '请输入 SKU 并查询商品' })
  if (!savedQuoteRows.value.some(row => row.available !== false && row.quote1 != null)) issues.push({ key:'quoteChannels', label:'报价渠道', message:'请至少加入一条需要保存的报价渠道' })
  if (savedQuoteRows.value.some(row => row.available !== false && !row.taxConfigured)) issues.push({ key:'taxPolicy', label:'税费与附加费', message: savedQuoteRows.value.find(row => row.available !== false && !row.taxConfigured && row.taxLabel?.includes('欧元'))?.taxLabel || '物流商税务或附加费属性待设置，请到对应财务模块补齐' })
  if (readiness.value && !readiness.value.ready && !(manualMode.value && readiness.value.logistics?.ready && readiness.value.finance?.ready)) issues.push({ key:'businessReadiness', label:'业务就绪条件', message:`报价业务尚未就绪：${readiness.value.missing.join('；')}` })
  if (p?.sku && logisticsLoadState.value === 'idle') issues.push({ key:'logisticsRules', label:'物流规则', message:'请加载当前商品的物流规则' })
  if (logisticsLoadState.value === 'loading') issues.push({ key:'logisticsRules', label:'物流规则', message:'物流规则正在加载，请稍候' })
  if (logisticsLoadState.value === 'stale') issues.push({ key:'logisticsRules', label:'物流规则', message:'当前为缓存规则，联网确认正式版本后才能保存' })
  if (logisticsLoadState.value === 'empty') issues.push({ key:'logisticsRules', label:'物流规则', message:'当前商品条件没有已发布的可用物流渠道' })
  if (logisticsLoadState.value === 'error') issues.push({ key:'logisticsRules', label:'物流规则', message:logisticsLoadError.value || '物流规则加载失败，请重试' })
  return issues
})
const displayedSaveValidationIssues = computed(() => showSaveValidation.value ? saveValidationIssues.value : [])
const hasQueriedQuotationProduct = computed(() => quotationHasInputs())
const logisticsSaveBlockReason = computed(() => countryLoads.value ? '国家渠道正在加载，请稍候' : countryLoadError.value || (logisticsLoadState.value === 'loading' ? '物流规则正在加载，请稍候'
  : hasQueriedQuotationProduct.value && logisticsLoadState.value === 'idle' ? '请先加载当前商品的物流规则'
  : logisticsLoadState.value === 'stale' ? '无法确认物流正式版本，暂不能保存'
    : logisticsLoadState.value === 'empty' ? '当前条件没有可用物流渠道'
      : logisticsLoadState.value === 'error' ? logisticsLoadError.value || '物流规则加载失败'
        : ''))
const displayedSaveBlockReason = computed(() => womensPricingBlock.value || batchSampleBlock.value || templateSaveBlockReason.value || specialPackagingError.value || commissionError.value || purchaseTaxBlockReason.value || (syncPending.value ? `${syncPending.value}；请核对并更新报价` : syncError.value || (syncRefreshing.value || productQueryBusy.value ? '最新资料正在读取，请稍候' : logisticsSaveBlockReason.value || displayedSaveValidationIssues.value[0]?.message || '')))
const retryingSavePreparation = ref(false)
const canRetrySavePreparation = computed(() => !draftInitializationFailed.value && Boolean(!financeSettingsAreHydrated() || syncPending.value || syncError.value || countryLoadError.value || ['error', 'stale'].includes(logisticsLoadState.value)))
async function retrySavePreparation() {
  if (retryingSavePreparation.value || savingQuotation.value || syncRefreshing.value || quoteLogisticsBusy() || financeSettingsAreLoading() || draftInitializationFailed.value) return
  retryingSavePreparation.value = true
  try {
    if (!financeSettingsAreHydrated() || (!syncPending.value && syncError.value)) {
      // Verify against the finance versions applied to this quote. A changed
      // configuration still requires the existing explicit update flow.
      // Do not reload the server draft or discard current form selections.
      const verified = await checkLiveVersions(undefined, true)
      if (verified) toast('资料核验已恢复，当前报价内容已保留')
    } else if (syncPending.value) await updateLiveQuotation()
    else await retryQuoteLogistics()
  } catch (error) { toast(error instanceof Error ? error.message : '重新检查失败，请重试') }
  finally { retryingSavePreparation.value = false }
}
const displayedInvalidFields = computed(() => [...new Set([...queryValidationFields.value, ...displayedSaveValidationIssues.value.map(issue => issue.key)])])
async function attemptSave() {
  if (savingQuotation.value) return
  const report = props.batchCapture && !batchCalculationActive
  if (report) emit('batchPreparing', true)
  try { await prepareAndSaveQuotation() }
  finally { if (report) emit('batchPreparing', false) }
}
async function prepareAndSaveQuotation() {
  if (recoveryRestoring.value || recoveryPending.value) { toast('请先完成更新后的内容恢复与核价'); return }
  if (fobActive.value) return
  if (templateSaveBlockReason.value) { toast(templateSaveBlockReason.value); return }
  if (purchaseTaxBlockReason.value) { toast(purchaseTaxBlockReason.value); return }
  if (savingQuotation.value) return
  if (countryLoads.value || countryLoadError.value) { toast(countryLoadError.value || '国家渠道正在加载，请稍候'); return }
  showSaveValidation.value = true
  if (saveValidationIssues.value.length) {
    toast(`暂时无法保存：还需完成 ${saveValidationIssues.value.length} 项必填内容`)
    return
  }
  savingQuotation.value = true
  let submittingQuotation = false
  try {
    if (!await checkLiveVersions(undefined, true)) { toast(syncPending.value || '当前输入或核验状态已变化，请重新确认后保存'); return }
    if (templateSaveBlockReason.value) { toast(templateSaveBlockReason.value); return }
    if (countryLoads.value || countryLoadError.value) { toast(countryLoadError.value || '国家渠道正在加载，请稍候'); return }
    await flushDraft()
    logisticsLoadState.value = 'ready'
    submittingQuotation = true
    await save()
  } catch (error) {
    // A draft version conflict is handled by the draft dialog, not repricing.
    if (submittingQuotation && error instanceof ApiError && error.status === 409) syncPending.value = error.message
    const details = error instanceof ApiError && error.fieldErrors.length
      ? `：${error.fieldErrors.map(item => item.message).join('；')}`
      : ''
    const requestId = error instanceof ApiError && error.requestId ? `（请求编号：${error.requestId}）` : ''
    toast(error instanceof Error ? `${error.message}${details}${requestId}` : '报价保存失败，请重试')
  } finally { savingQuotation.value = false }
}
function locateValidationIssue(key: string) {
  if (key === 'financeSettings') { void retrySavePreparation(); return }
  const selector = ['manualPricing','shippingNote','customerName','quoteMode','productCategory','sku','logisticsAttribute','customerGrade','monthlySalesEstimate','commissionThreshold'].includes(key)
    ? `[data-validation-field="${key}"]`
    : key === 'workspaceInitialization' ? '.draft-status-bar'
    : key === 'taxPolicy' || key === 'businessReadiness'
      ? '.quote-preview'
      : '.matrix-mode-panel'
  const target = document.querySelector<HTMLElement>(selector)
  target?.scrollIntoView({ behavior:'smooth', block:'center' })
  window.setTimeout(() => target?.querySelector<HTMLElement>('input,select,button')?.focus(), 380)
}
async function copyQuoteRows(rows: QuotationMatrixRow[], comparison?: QuotationComparisonCopy) {
  try { appUpdate.assertCurrent() } catch (error) { toast(error instanceof Error ? error.message : '系统已更新，请刷新后重新报价'); return }
  if (purchaseTaxBlockReason.value) { toast(purchaseTaxBlockReason.value); return }
  if (specialPackagingError.value) { toast(specialPackagingError.value); return }
  if (commissionError.value) { toast(commissionError.value); return }
  if (!rows.length) {
    toast('请先添加需要复制的报价渠道')
    return
  }
  const unit = isBundleQuotation(quoteMode.value) ? '套' : '件'
  const quantities = comparison?.quantities || [1, 2, 3]
  const values = [
    ['国家', '报价区域', '物流商', '运输渠道', '预计时效', '物流商税务属性', '关税（USD/单）', '附加费属性', '附加费（USD/单）', ...quantities.flatMap(quantity => [`${quantity}${unit}（USD）`, `${quantity}${unit}（CNY）`])],
    ...rows.map((row, index) => [
      row.country,
      row.quoteRegion || '全国统一',
      row.carrier,
      row.transport + (row.availabilityMessage ? '（' + row.availabilityMessage + '）' : '') + ' ' + (comparison?.reasons[index] || quantities.map(quantity => row.quantityMessages?.[String(quantity)])).filter(Boolean).join('；'),
      row.eta,
      row.taxFeeMode === 'no-tax' ? '无关税' : row.taxIncluded ? '免税' : row.taxFeeMode !== 'missing' ? '不免税' : '物流商税务属性待设置',
      row.taxFeeMode === 'fixed-order' ? row.countryFixedTaxUsd.toFixed(2) : '',
      row.surchargeLabel || '无附加费',
      row.surchargeEnabled ? Number(row.surchargeUsd || 0).toFixed(2) : '',
      ...(comparison?.prices[index] || [row.quote1, row.quote2, row.quote3]).flatMap(price => price == null ? ['', ''] : [price.toFixed(2), quoteCnyFromUsd(price, exchange.value.usd).toFixed(2)]),
    ]),
  ]
  const excelText = values
    .map(row => row.map(cell => String(cell).replace(/[\t\r\n]+/g, ' ')).join('\t'))
    .join('\r\n')
  try {
    await navigator.clipboard.writeText(excelText)
  } catch {
    try { appUpdate.assertCurrent() } catch (error) { toast(error instanceof Error ? error.message : '系统已更新，请刷新后重新报价'); return }
    const textarea = document.createElement('textarea')
    textarea.value = excelText
    textarea.style.position = 'fixed'
    textarea.style.opacity = '0'
    document.body.appendChild(textarea)
    textarea.select()
    document.execCommand('copy')
    textarea.remove()
  }
  const countryCount = new Set(rows.map(row => row.country)).size
  toast(`已复制 ${countryCount} 个国家、${rows.length} 条渠道报价，打开 Excel 后按 Ctrl+V 粘贴`)
}
function useLogistics(p: Product, option: { country: string; quoteRegion?: string; channelKey: string; rule: string; carrier: string; freight: number }) {
  if (purchaseTaxBlockReason.value) { toast(purchaseTaxBlockReason.value); return }
  const quantity = isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)
  const current = quantityCostBreakdown(p, option.rule, quantity, option.country, option.carrier, option.quoteRegion || '', option.channelKey)
  if (!current?.tax.configured) { toast('该渠道在当前主报价数量下不可报价；已选渠道清单保留，请在下方报价单核对数量与价格'); return }
  selectedQuoteRegions.value[option.country] = option.quoteRegion || ''
  p.country = option.country
  p.channel = option.carrier
  p.rule = option.rule
  p.selectedChannelKey = option.channelKey
  p.freight = current.freight
  p.manualFreight = false
  p.status = '已试算'
  toast(canViewLogisticsCost.value ? `已采用“${option.rule}”，运费 ¥${current.freight.toFixed(2)}` : `已采用“${option.rule}”`)
}
function logisticsSamplesFor(row: QuotationMatrixRow, p: Product, extraQuantities: number[] = []) {
  const quantities = [...new Set([...extraQuantities, 1, 2, 3, Math.max(1, customQuoteQuantity.value || 1), isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)])]
  const rule = logisticsRules.find(item => item.id === row.ruleId)
  return quantities.map(quantity => {
    const weightKg = isBundleQuotation(quoteMode.value) ? bundleGoodsWeight(quantity) : singleActualWeight(p, quantity)
    const result = rule ? calculateLogisticsFee(rule, row.country, weightKg, [p.logisticsAttribute], undefined, row.quoteRegion) : null
    return { quantity, input: { country: row.country, zoneName: rule ? billingQuoteRegion(rule, row.country, row.quoteRegion) ?? '' : '', weightKg, marks: [p.logisticsAttribute] },
      total: result ? Number(result.total.toFixed(2)) : null,
      etaMinDays: result?.price.etaMinDays || 0, etaMaxDays: result?.price.etaMaxDays || 0 }
  })
}
function missingQuantityReason(p: Product, name: string, channelKey: string, country: string, region: string, quantity: number) {
  if (quoteLogisticsBusy()) return '渠道正在加载，请稍候'
  if (logisticsLoadState.value === 'error' || countryLoadError.value) return '渠道加载失败，请重试'
  if (purchaseTaxBlockReason.value) return purchaseTaxBlockReason.value
  const rule = logisticsRuleForChannel(name, channelKey)
  const weight = isBundleQuotation(quoteMode.value) ? bundleGoodsWeight(quantity) : singleActualWeight(p, quantity)
  return logisticsUnavailableReason(rule, country, weight, [p.logisticsAttribute], region, quantity,
    isBundleQuotation(quoteMode.value) ? '套' : '件') || '当前条件暂无可用运价'
}
function unavailableTemplateReason(preset: {country:string;channelKey?:string;quoteRegion?:string;rule?:string}, quantity = 1) {
  if (preset.channelKey && logisticsLoadState.value === 'ready' && loadedQuoteCountries.value.includes(preset.country)
    && !financeAllowedChannelKeys(financePolicies.value, products.value[0].logisticsAttribute, preset.country).has(preset.channelKey)) return '渠道已停用或未获当前物流属性授权'
  return missingQuantityReason(products.value[0], preset.rule || '', preset.channelKey || '', preset.country, preset.quoteRegion || '', quantity)
}
function womensSamplesFor(row: QuotationMatrixRow, p: Product, quantities: number[]): WomensPricingSample[] | undefined {
  if (!isWomensQuotation(quoteMode.value) || !womensPricing.value) return undefined
  if (row.available === false) return []
  return [...new Set([1,2,3,Math.max(1,customQuoteQuantity.value||1),isBundleQuotation(quoteMode.value)?1:Math.max(1,p.quantity),...quantities])].flatMap(quantity => {
    const price = quantityCostBreakdown(p, row.rule, quantity, row.country, row.carrier, row.quoteRegion || '', row.channelKey)
    return price ? [womensPricingSample(womensPricing.value!, price.cost, exchange.value.usd, quantity)] : []
  })
}
function buildQuoteOptions() {
  const p = products.value[0]
  const selectedMatrixRows = savedQuoteRows.value
  const snapshotQuantity = isBundleQuotation(quoteMode.value) ? 1 : Math.max(1, p.quantity)
  const snapshotBaseWeightKg = isBundleQuotation(quoteMode.value) ? bundleBaseWeight(1) : singleBaseWeight(p, snapshotQuantity)
  const snapshotPackagingWeightKg = isBundleQuotation(quoteMode.value) ? bundlePackagingWeight(1) : singlePackagingWeight(p, snapshotQuantity)
  const snapshotWeightKg = sumDecimal(snapshotBaseWeightKg, snapshotPackagingWeightKg, specialPackagingWeightKg.value)
  return selectedMatrixRows.map((row) => {
    const billingRule = logisticsRules.find(rule => rule.id === row.ruleId)
    const billingRegion = row.available === false ? (row.quoteRegion || '') : billingRule ? billingQuoteRegion(billingRule, row.country, row.quoteRegion) : null
    if (billingRegion === null) throw new Error('报价分区已失效，请重新选择渠道后报价')
    const countryCode = quotationCountries(p).find(country => country.name === row.country)?.code
      || logisticsCountries.find(country => country.name === row.country)?.code
      || ''
    return {
      id: `${row.country}::${row.quoteRegion || '全国统一'}::${row.channelKey || `${row.ruleId}::${row.carrier}::${row.channelCode || row.transport}`}`,
      womensPricingSamples: womensSamplesFor(row, p, []),
      quoteSheetKey: quoteSheetRowKey(row),
      country: row.country,
      quoteRegion: billingRegion,
      countryCode,
      carrier: row.carrier,
      channel: row.transport,
      deliveryModes: row.deliveryModes,
      rule: row.rule,
      eta: row.eta,
      channelKey: row.channelKey,
      ruleId: String(row.ruleId || ''),
      channelCode: row.channelCode,
      available: row.available,
      availabilityMessage: row.availabilityMessage,
      quantityMessages: row.quantityMessages,
      freightCny: row.freight,
      logisticsChannelId: logisticsRules.find(rule => rule.id === row.ruleId)?.logisticsChannelId,
      logisticsVersionId: logisticsRules.find(rule => rule.id === row.ruleId)?.logisticsVersionId,
      logisticsSamples: row.available === false ? [] : logisticsSamplesFor(row, p),
      logisticsInput: {
        country: row.country,
        baseWeightKg: snapshotBaseWeightKg,
        packagingWeightKg: sumDecimal(snapshotPackagingWeightKg, specialPackagingWeightKg.value),
        standardPackagingWeightKg: snapshotPackagingWeightKg,
        specialPackagingWeightKg: specialPackagingWeightKg.value,
        quantity: snapshotQuantity,
        weightKg: snapshotWeightKg,
        zoneName: billingRegion,
        marks: [p.logisticsAttribute],
      },
      totalCostCny: row.totalCostCny,
      profitCny: row.profitCny,
      quoteCny: row.quoteCny,
      isPrimary: row.available !== false && row.country === p.country && (p.selectedChannelKey ? row.channelKey === p.selectedChannelKey : row.rule === p.rule && row.carrier === p.channel) && (row.quoteRegion || '') === quoteRegionForCountry(p.country),
      quote1Usd: row.quote1,
      quote2Usd: row.quote2,
      quote3Usd: row.quote3,
      quoteCustomUsd: row.quoteCustom,
      taxIncluded: row.taxIncluded,
      taxConfigured: row.taxConfigured,
      taxRatePercent: row.taxRatePercent,
      countryFixedTaxUsd: row.countryFixedTaxUsd,
      taxFeeMode: row.taxFeeMode,
      taxCalculations: row.taxCalculations,
      taxLabel: row.taxLabel,
      surchargeEnabled: row.surchargeEnabled,
      surchargeConfigured: row.surchargeConfigured,
      surchargeExempt: row.surchargeExempt,
      surchargeUsd: row.surchargeUsd,
      surchargeLabel: row.surchargeLabel,
      tax1Usd: row.tax1Usd,
      tax2Usd: row.tax2Usd,
      tax3Usd: row.tax3Usd,
      taxCustomUsd: row.taxCustomUsd,
    }
  })
}
function selectedQuoteSummary(quoteOptions: ReturnType<typeof buildQuoteOptions>) {
  const primaryIndex = quoteOptions.findIndex(option => option.isPrimary && option.available !== false && option.quote1Usd != null)
  const index = primaryIndex >= 0 ? primaryIndex : quoteOptions.findIndex(option => option.available !== false && option.quote1Usd != null)
  const option = quoteOptions[index]
  if (!option) return null
  const rule = logisticsRuleForChannel(option.rule, option.channelKey)
  const sourceRow = savedQuoteRows.value.find(row => row.channelKey === option.channelKey && row.country === option.country
    && rule && billingQuoteRegion(rule, row.country, row.quoteRegion) === option.quoteRegion)
  if (!sourceRow) return null
  const price = quantityCostBreakdown(products.value[0], option.rule, 1, option.country, option.carrier, sourceRow.quoteRegion || '', option.channelKey)
  if (!price || !Number.isFinite(price.quoteUsd) || !Number.isFinite(price.cost)) return null
  quoteOptions.forEach((item, i) => { item.isPrimary = i === index })
  return { country: option.country, carrier: option.carrier, channel: option.channel, rule: option.rule,
    systemQuoteUsd: price.quoteUsd, systemQuoteCny: price.quoteCny, totalCostCny: price.cost }
}
const quotationPreview = ref<InstanceType<typeof QuotationPreviewSave> | null>(null)
let submitOrdinaryQuotation = quotationSubmitter()
async function calculateBatchItem(sku: string, conditions: QuotationDraftPayload, quantities: number[]) {
  if (!props.batchCapture) throw new Error('此操作仅用于批量单品工作区')
  if (batchCalculationActive) throw new Error('上一项 SKU 尚未结束，请稍候')
  batchReturnConditions = JSON.parse(JSON.stringify(conditions))
  batchCalculationActive = true
  try {
    batchCaptured = undefined
    notice.value = ''
    const payload = JSON.parse(JSON.stringify(conditions)) as QuotationDraftPayload
    if (!props.batchShipping && !isSingleQuotation(payload.quoteMode)) throw new Error('批量单品只支持普通单品或女装单品报价')
    payload.skuSearch = sku; payload.product.sku = sku
    payload.product.weightSource = 'purchase'; payload.product.manualWeight = 0
    payload.product.primaryChannelKey = ''; payload.product.primaryRule = ''; payload.product.primaryCarrier = ''
    payload.bundleItems = []
    batchQuantities.value = quantities
    if (props.batchShipping) {
      const entry = props.shippingEntries?.find(row => row.id === sku)
      if (!entry) throw new Error('该克重已移出本批，请重新生成')
      applyShippingEntry(payload, entry)
      await applyDraftPayload(payload, new Map(), { restoreQuotation: true })
      batchShippingRevision.value++
    } else {
      const purchase = await loadPurchaseProduct(sku)
      if (!purchase.quoteReady) throw new Error(purchaseQuoteBlockingMessage(purchase) || sku + '：采购资料不完整')
      await applyDraftPayload(payload, new Map([[sku, purchase]]), { restoreQuotation: true })
    }
    draftReady.value = true
    const deadline = Date.now() + 45000
    while (!viewDisposed && Date.now() < deadline) {
      await nextTick()
      // In quick mode the inactive template keeps a pending restored selection.
      // Only the chosen matrix may block this SKU; waiting on the hidden one times out.
      if (!countryLoads.value && logisticsLoadState.value !== 'loading' && (quoteMatrixMode.value !== 'template' || templateSelectionState.value !== 'loading') && !financeSettingsAreLoading()) break
      await new Promise(resolve => window.setTimeout(resolve, 100))
    }
    if (viewDisposed) throw new Error('批量工作区已关闭')
    if (Date.now() >= deadline) throw new Error('渠道加载超时，请重试该 SKU')
    await nextTick()
    await attemptSave()
    const captured = batchCaptured as import('@/services/batchSingleQuotation').BatchSingleItem | undefined
    if (!captured) throw new Error(notice.value || saveValidationIssues.value.map(i => i.message).join('；') || '该条数据暂不能报价，请核对渠道')
    if (props.batchShipping) {
      captured.entryId = sku
      captured.sheet.rows.forEach(row => { row.sku = batchItemLabel(captured) })
    }
    return captured
  } finally { batchCalculationActive = false }
}
function applyShippingEntry(payload: QuotationDraftPayload, entry: ShippingBatchEntry) {
  payload.quoteMode = 'shipping-only'; payload.manualPricing = { costCny: 0, weightGrams: Number(entry.weight) }
  payload.shippingNote = entry.note.trim(); payload.skuSearch = ''; payload.product.sku = ''; payload.bundleItems = []
  payload.specialPackagingGrams = 0
  payload.product.primaryChannelKey = ''; payload.product.primaryRule = ''; payload.product.primaryCarrier = ''
}
function primeBatchShipping(entry: ShippingBatchEntry) {
  if (!props.batchShipping || !batchReady.value) return
  quoteMode.value = 'shipping-only'; batchSampleSku.value = entry.id; batchSampleError.value = ''; batchReturnConditions = undefined
  manualCost.value = '0'; manualWeightGrams.value = entry.weight; shippingNote.value = entry.note
}
function primeBatchProduct(purchase: PurchaseProductRecord) {
  if (!props.batchCapture || !batchReady.value) return
  batchSampleSku.value = purchase.sku
  batchSampleError.value = ''
  batchReturnConditions = undefined
  rememberPurchase(purchase)
  skuSearch.value = purchase.sku
  applyPurchaseRecord(products.value[0], purchase)
  products.value[0].status = '采购资料已查询，请设置客户与渠道条件'
}
async function selectBatchSample(sku: string, restore = false) {
  if (!props.batchCapture || batchSampleSwitching.value || batchCalculationActive || savingQuotation.value) return
  if (!props.batchSkus?.includes(sku)) return
  if (!restore && sku === batchSampleSku.value && products.value[0]?.sku === sku && !batchSampleError.value) return
  const payload = JSON.parse(JSON.stringify(restore && batchReturnConditions ? batchReturnConditions : draftPayload())) as QuotationDraftPayload
  batchSampleSku.value = sku
  batchSampleSwitching.value = true; batchSampleError.value = ''
  emit('batchSampleBusy', true)
  try {
    if (props.batchShipping) {
      const entry = props.shippingEntries?.find(row => row.id === sku)
      if (!entry) throw new Error('未找到该克重')
      applyShippingEntry(payload, entry)
      await applyDraftPayload(payload, new Map(), { restoreQuotation: true })
      draftReady.value = true; batchReturnConditions = undefined
      return
    }
    const purchase = await loadPurchaseProduct(sku)
    if (viewDisposed) return
    if (!purchase.quoteReady) throw new Error(purchaseQuoteBlockingMessage(purchase) || '采购资料不完整')
    if (!isSingleQuotation(payload.quoteMode)) throw new Error('批量单品只支持普通单品或女装单品报价')
    payload.skuSearch = sku; payload.product.sku = sku
    payload.product.weightSource = 'purchase'; payload.product.manualWeight = 0
    payload.product.primaryChannelKey = ''; payload.product.primaryRule = ''; payload.product.primaryCarrier = ''; payload.bundleItems = []
    await applyDraftPayload(payload, new Map([[sku, purchase]]), { restoreQuotation: true })
    draftReady.value = true
    batchReturnConditions = undefined
  } catch (error) {
    batchSampleError.value = `样例 ${sku} 加载失败：${error instanceof Error ? error.message : '请重试'}`
  } finally { batchSampleSwitching.value = false; emit('batchSampleBusy', false) }
}
async function restoreBatchSample() {
  const sku = props.batchSkus?.includes(batchSampleSku.value) ? batchSampleSku.value : props.batchSkus?.[0]
  if (sku) await selectBatchSample(sku, true)
}
watch(() => props.batchSkus, skus => {
  if (props.batchCapture && batchSampleSku.value && skus?.length && !skus.includes(batchSampleSku.value) && !batchCalculationActive) void selectBatchSample(skus[0]!)
})
defineExpose({ calculateBatchItem, batchReady, primeBatchProduct, primeBatchShipping, restoreBatchSample, resetBatchShippingChannels: invalidateManualQuery })
async function persistQuotation(input: Parameters<typeof createQuotationRecord>[0]) {
  if (props.batchCapture) throw new Error('批量报价只能通过批量报价单保存')
  const userId = currentAuthUser.value.id
  const customer = { name: input.customerName, selectedCustomerId: input.customerOperation?.id || '' }
  let record: Awaited<ReturnType<typeof createQuotationRecord>>
  if (!draftSource.value) record = await submitOrdinaryQuotation(input)
  else {
    await flushDraft()
    window.clearTimeout(draftTimer)
    draftReady.value = false
    try { record = await submitWithdrawn(draftSource.value, draftVersion.value, input) }
    catch (error) { draftReady.value = true; throw error }
  }
  rememberQuotationCustomer(userId, customer)
  return record
}
async function save() {
  if (fobActive.value) return
  await nextTick() // Capture the editor only after recalculated parent props reach it.
  if (purchaseTaxBlockReason.value) { toast(purchaseTaxBlockReason.value); return }
  if (specialPackagingError.value) { toast(specialPackagingError.value); return }
  if (commissionError.value) { toast(commissionError.value); return }
  if (shippingNoteError.value) { toast(shippingNoteError.value); return }
  if (draftInitializationFailed.value) { toast(draftError.value || '报价工作区读取失败，请查看顶部错误提示'); return }
  if (!financeSettingsAreHydrated()) { toast(financeSettingsLoadError() || '财务设置尚未完整加载，请重试读取后保存'); return }
  const p = products.value[0]
  if (!customerOperation.value.configured) { toast(customerOperation.value.message); return }
  const customer = customerName.value.trim()
  const selectedMatrixRows = savedQuoteRows.value
  if (!customer) { toast('请先填写客户名称，再保存报价记录'); return }
  if (!quotationHasInputs()) { toast('请先查询商品并完成物流试算，再保存报价记录'); return }
  if (!selectedMatrixRows.length) { toast('请至少选择一条需要保存的报价渠道'); return }
  if (selectedMatrixRows.some(row => row.available !== false && !row.taxConfigured)) { toast(selectedMatrixRows.find(row => row.available !== false && !row.taxConfigured && row.taxLabel?.includes('欧元'))?.taxLabel || '物流商税务或附加费属性待设置，请先到财务设置补齐'); return }
  const templateSnapshot = quoteMatrixMode.value === 'template' ? activeTemplateSnapshot.value : null
  const saveSignature = draftSignature()
  const quoteOptions = buildQuoteOptions()
  const summary = selectedQuoteSummary(quoteOptions)
  if (!summary) { toast('首选渠道无法计算1件报价，请重新选择可计价渠道后保存'); return }
  const productSummary = quoteMode.value === 'shipping-only' ? shippingQuotationSummary(shippingNote.value) : manualMode.value ? quotationModeLabels[quoteMode.value] : isBundleQuotation(quoteMode.value)
    ? bundleItems.value.filter(item => item.sku).map(item => `${item.sku} × ${item.quantityPerSet}`).join(' + ') || '组合 SKU'
    : p.name
  const recordBundleItems = isBundleQuotation(quoteMode.value) ? bundleItems.value.filter(item => item.sku).map(item => {
    return {
      sku: item.sku.trim().toUpperCase(),
      purchaseTier: normalizePurchaseTier(item.purchaseTier, monthlySalesEstimate.value),
      name: item.name,
      quantityPerSet: normalizedBundleSets(item.quantityPerSet),
      effectiveWeightKg: item.customWeightKg == null ? Math.max(0, item.weightKg) : Math.max(0, Number(item.customWeightKg) || 0),
      purchaseBaseUnitPriceCny: Math.max(0, item.purchaseBaseUnitPrice),
      purchaseInvoiceType: item.purchaseInvoiceType || undefined,
      purchaseInvoiceRatePercent: Math.max(0, item.purchaseInvoiceRatePercent),
      purchaseInvoiceTaxApplied: item.purchaseInvoiceTaxApplied,
      purchaseUnitPriceCny: Math.max(0, item.purchaseUnitPrice),
      domesticFreightPerUnitCny: Math.max(0, item.purchaseFreightPerUnit),
    }
  }) : undefined
  let captured: Awaited<ReturnType<NonNullable<typeof quotationPreview.value>['captureForSave']>>
  try {
    captured = await quotationPreview.value?.captureForSave()
    if (!captured || captured.rows.length!==quoteOptions.length || quoteOptions.some(option=>!captured!.rows.some(row=>row.key===option.quoteSheetKey))) {
      throw new Error('客户报价渠道与保存渠道不一致，请重新预览')
    }
  }
  catch (error) { toast(error instanceof Error ? error.message : '客户报价无法保存'); return }
  if (saveSignature !== draftSignature() || !quotationHasInputs()) { toast('报价条件已变化，请重新查询后保存'); return }
  if (manualMode.value || isWomensQuotation(quoteMode.value)) {
    for (const option of quoteOptions) {
      const source = selectedMatrixRows.find(row => quoteSheetRowKey(row) === option.quoteSheetKey)!
      if (option.available !== false) option.logisticsSamples = logisticsSamplesFor(source, p, captured.quantities)
      option.womensPricingSamples = womensSamplesFor(source, p, captured.quantities)
    }
  }
  // Persist the preview order in the option array, so reopening and copying use the same sequence.
  const previewOrder = new Map(captured.rows.map((row, index) => [row.key, index]))
  quoteOptions.sort((a, b) => previewOrder.get(a.quoteSheetKey)! - previewOrder.get(b.quoteSheetKey)!)
  const snapshot = captured ? { quantityUnits: captured.quantityUnits, photos: captured.photos, showPhotos: captured.showPhotos, rowOrder: captureQuoteRowOrder(captured.rowOrderKeys, key => quoteOptions.find(option => option.quoteSheetKey === key)?.id), averagePlans: mapAveragePlans(captured.averagePlans, key => quoteOptions.find(option => option.quoteSheetKey === key)?.id), hiddenOptionIds: quoteOptions.filter(option => captured.hiddenRowKeys?.includes(option.quoteSheetKey)).map(option => option.id), sizeRules: captured.sizeRules, sizeRulesEnabled: captured.sizeRulesEnabled, contact: captured.contact, quantities: captured.quantities, rows: quoteOptions.map(option => {
    const row = captured!.rows.find(row => row.key === option.quoteSheetKey)
    return { optionId: option.id, prices: row!.prices }
  }) } : undefined
  const systemQuantityQuotes = captured ? { quantities:captured.quantities, rows:quoteOptions.map(option=>({ optionId:option.id, prices:captured!.rows.find(row=>row.key===option.quoteSheetKey)!.systemPrices })) } : undefined
  const input: Parameters<typeof createQuotationRecord>[0] = {
    priorityProcessing: priorityProcessing.value,
    womensPricing: isWomensQuotation(quoteMode.value) ? JSON.parse(JSON.stringify(womensPricing.value)) : undefined,
    financeVersions: { ...appliedFinanceVersions },
    customerQuote:snapshot, systemQuantityQuotes,
    ...(manualMode.value ? { manualPricing: manualPricing.value! } : {}),
    ...(quoteMode.value === 'shipping-only' ? { shippingNote: normalizeShippingNote(shippingNote.value) } : {}),
    weightSnapshot: manualMode.value ? undefined : buildQuotationWeightSnapshot(isBundleQuotation(quoteMode.value)
      ? bundleItems.value.filter(item => item.sku).map(item => ({sku:item.sku, quantityPerSet:normalizedBundleSets(item.quantityPerSet), baseWeightKg:item.customWeightKg ?? item.weightKg, weightSource:item.customWeightKg == null ? 'purchase' as const : 'manual' as const, purchaseWeightKg:item.weightKg}))
      : [{sku:p.sku, quantityPerSet:1, baseWeightKg:singleBaseWeight(p,1), weightSource:p.weightSource, purchaseWeightKg:p.netWeight}],
      parseSpecialPackagingGrams(specialPackagingGrams.value)!, [...new Set([1,2,3,customQuoteQuantity.value,isBundleQuotation(quoteMode.value)?1:p.quantity,...captured.quantities])]),
    purchaseVersions: Object.fromEntries(activePurchaseSkus().map(sku => [sku, purchaseRevision(findPurchaseProduct(purchaseRecords.value, sku)) || ''])),
    logisticsRevision: logisticsRevision.value,
    salespersonName: currentSalespersonName.value, salespersonAccount: currentSalespersonAccount.value,
    customerOperation: customerOperation.value.snapshot,
    customerName: customer, quoteMode: quoteMode.value, productSummary,
    productImage: manualMode.value ? '' : isBundleQuotation(quoteMode.value)
      ? (bundleItems.value.map(item => preferredQuotationImage(item.physicalImage, item.image)).find(Boolean) || '')
      : preferredQuotationImage(p.physicalImage, p.image),
    primarySku: manualMode.value ? '' : isBundleQuotation(quoteMode.value) ? recordBundleItems!.map(item => item.sku).join('、') : p.sku,
    bundleItems: recordBundleItems,
    productCategory: productCategory.value,
    purchaseBaseUnitPriceCny: isSingleQuotation(quoteMode.value) ? Math.max(0, p.purchaseBaseUnitPrice) : undefined,
    purchaseInvoiceType: isSingleQuotation(quoteMode.value) ? (p.purchaseInvoiceType || undefined) : undefined,
    purchaseInvoiceRatePercent: isSingleQuotation(quoteMode.value) ? Math.max(0, p.purchaseInvoiceRatePercent) : undefined,
    purchaseInvoiceTaxApplied: isSingleQuotation(quoteMode.value) ? p.purchaseInvoiceTaxApplied : undefined,
    purchaseUnitPriceCny: isSingleQuotation(quoteMode.value) ? Math.max(0, p.purchase) : undefined,
    domesticFreightPerUnitCny: isSingleQuotation(quoteMode.value) ? Math.max(0, p.purchaseFreightPerUnit) : undefined,
    volumetricEnabled: false,
    packageLengthCm: isSingleQuotation(quoteMode.value) ? p.packageLengthCm : undefined,
    packageWidthCm: isSingleQuotation(quoteMode.value) ? p.packageWidthCm : undefined,
    packageHeightCm: isSingleQuotation(quoteMode.value) ? p.packageHeightCm : undefined,
    defaultVolumeDivisor: isSingleQuotation(quoteMode.value) ? Math.max(1, Number(p.volumeDivisor) || 8000) : undefined,
    logisticsAttribute: p.logisticsAttribute, ...summary,
    customerGrade: isWomensQuotation(quoteMode.value) ? '女装自动系数' : customerGradeLabel(selectedCustomerGrade.value), monthlySalesEstimate: monthlySalesEstimate.value, commissionThreshold: parseCommissionThreshold(commissionThreshold.value), exchangeRate: exchange.value.usd,
    matrixMode: quoteMatrixMode.value,
    quotationTemplateId: templateSnapshot?.id,
    quotationTemplateName: templateSnapshot?.name,
    customQuoteQuantity: Math.max(1, customQuoteQuantity.value || 1),
    quoteOptions,
    specifiedQuotes: selectedMatrixRows.map(row => ({ country: row.country, quoteRegion: row.quoteRegion, carrier: row.carrier, channel: row.transport, rule: row.rule, eta: row.eta, quote1Usd: row.quote1, quote2Usd: row.quote2, quote3Usd: row.quote3, quoteCustomUsd: row.quoteCustom })),
  }
  if (props.batchCapture) {
    const sheet = quotationPreview.value?.captureSheet()
    if (!sheet || sheet.issues.length) { toast(sheet?.issues.join('；') || '报价单尚未准备好'); return }
    batchCaptured = JSON.parse(JSON.stringify({ input, conditions: draftPayload(), sheet }))
    if (props.batchShipping && batchCaptured) {
      batchCaptured.entryId = batchSampleSku.value
      batchCaptured.sheet.rows.forEach(row => { row.sku = batchItemLabel(batchCaptured!) })
    }
    if (!batchCalculationActive) emit('batchCaptured', batchCaptured!)
    return
  }
  const editedSource = draftSource.value
  const record = await persistQuotation(input)
  const countryCount = new Set(selectedMatrixRows.map(row => row.country)).size
  draftVersion.value = -1
  draftUpdatedAt.value = ''
  await resetLocalDraft({ name: customer, selectedCustomerId: record.customerOperation?.id || '' })
  toast(`报价已保存：${record.no}（1 张报价单 · ${countryCount} 个国家 · ${selectedMatrixRows.length} 条渠道）`)
  if (editedSource) {
    void refreshReviewNotifications()
    await router.replace({ path: '/quotation/my-records', query: editedSource.quotationBatch ? { batch: editedSource.quotationBatch.no } : { record: editedSource.id } })
  }
}
function toast(message: string) {
  notice.value = message
  window.setTimeout(() => { if (notice.value === message) notice.value = '' }, 2400)
}
function draftTime(value: string) {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '' : date.toLocaleString('zh-CN', { hour12: false })
}
const draftStatusText = computed(() => draftStatus.value === 'loading' ? '正在读取服务器草稿'
  : draftStatus.value === 'saving' ? '正在自动保存'
    : draftStatus.value === 'dirty' ? '内容已修改，等待自动保存'
      : draftStatus.value === 'saved' ? `${draftRestored.value ? '已恢复并保存草稿' : '草稿已保存'}${draftUpdatedAt.value ? ` · ${draftTime(draftUpdatedAt.value)}` : ''}`
        : draftStatus.value === 'error' ? `草稿保存失败：${draftError.value}`
          : draftStatus.value === 'conflict' ? '草稿已在另一个页面更新，请处理冲突'
            : '自动草稿已开启')
</script>

<template>
  <div class="jerry-app">
    <QuotationFeatureBoundary v-if="!batchCapture && typeof route.query.fobCorrection==='string'" :key="String(route.query.fobCorrection)+currentAuthUser.account" label="FOB退回修正" @close="router.push({path: '/quotation/my-records',query:{record:route.query.fobCorrection}})">
      <FobCorrectionDialog :key="String(route.query.fobCorrection)+currentAuthUser.account" :id="String(route.query.fobCorrection)" :rate="fobRate" :policy="fobSmallOrderPolicy" :finance-pending="financeSettingsAreLoading() || !financeSettingsAreHydrated() && !financeSettingsLoadError()" :finance-error="financeSettingsLoadError()" @close="router.push({path: '/quotation/my-records',query:{record:route.query.fobCorrection}})" />
    </QuotationFeatureBoundary>

    <main class="quotation-page" :inert="quotationRecoveryState.busy || recoveryRestoring || (!fobActive && syncRefreshing) || undefined">
      <section v-if="recoveryNotice" class="live-data-notice" role="status">
        <span>{{ recoveryNotice }}</span><button v-if="recoveryPending && !recoveryRestoring" type="button" @click="restoreUpdateRecovery(recoveryPending)">重试恢复</button>
      </section>
      <p v-if="!fobActive && logisticsRebuilding" role="status" class="notice">物流价格正在重建，新报价提交已暂停；请等待基准审核完成。</p>
      <section v-if="!fobActive && (syncPending || syncError || syncRefreshing)" class="live-data-notice" role="status">
        <span>{{ syncRefreshing ? '正在更新报价，保留当前填写内容…' : syncPending ? `${syncPending}；请核对并更新报价。` : `同步暂不可用：${syncError}` }}</span>
        <button type="button" :disabled="syncRefreshing || savingQuotation || retryingSavePreparation || financeSettingsAreLoading()" @click="retrySavePreparation">{{ syncRefreshing ? '更新中…' : retryingSavePreparation ? '核验中…' : syncPending ? '更新报价' : '重试核验' }}</button>
      </section>
      <section v-if="fobActive && syncError" class="live-data-notice" role="status">汇率核验暂不可用：{{ syncError }}。系统将自动重试，当前输入仍保留。</section>

      <QuotationHeader v-if="!batchCapture" :salesperson="selectedSalesperson" :rate="fobActive ? fobRate : exchange.usd" :status="fobActive ? fobStatus : products[0]?.status || '待查询'" :mode-label="fobActive ? 'FOB（批发）报价' : quotationModeLabels[quotationInputMode(quoteMode)]" @show-rule="fobActive ? fobPanel?.openRules() : showRule=true" />


      <template v-if="!fobActive">
      <section v-if="!draftSource" class="draft-status-bar" aria-live="polite">
        <span><b>{{ draftInitializationFailed ? `报价工作区读取失败：${draftError}` : !draftReady ? '正在加载报价工作区…' : '报价仅在点击“保存报价”后保存' }}</b><small>当前输入不会自动保存；提交成功后会记住客户名称。</small></span>
        <button v-if="draftInitializationFailed" type="button" @click="retryDraftInitialization">重试读取</button>
        <button v-else-if="draftReady && draftStatus === 'dirty'" type="button" :disabled="clearingDraft || savingQuotation" @click="clearDraft">清空重新开始</button>
      </section>
      <section v-else class="draft-status-bar" :class="draftStatus" aria-live="polite">
        <i>{{ draftStatus === 'saved' ? '✓' : draftStatus === 'error' || draftStatus === 'conflict' ? '!' : '↻' }}</i>
        <span><b>{{ draftStatusText }}</b><small>切换模块后，可从小铃铛继续编辑该报价；重新提交成功后自动移除待办。</small></span>
        <button v-if="draftStatus === 'conflict'" type="button" @click="showDraftConflictDialog=true">处理草稿冲突</button><button v-if="draftStatus === 'error'" type="button" @click="draftInitializationFailed ? retryDraftInitialization() : flushDraft()">{{ draftInitializationFailed ? '重试读取' : '重试保存' }}</button>
        <button v-if="draftVersion >= 0 || draftDirty" type="button" :disabled="clearingDraft || savingQuotation" @click="clearDraft">{{ draftSource ? '放弃编辑并取消报价' : '清空重新开始' }}</button>
      </section>

      <section v-if="draftChannelNotice" class="live-data-notice" role="status">{{ draftChannelNotice }}</section>
      <section v-if="draftSource" class="draft-status-bar withdrawn-context"><span><b>撤回编辑 · {{ draftSource.primarySku || draftSource.no }}</b><small>客户：{{ draftSource.customerName || customerName }} · 报价单号：{{ draftSource.no }}<template v-if="draftSource.quotationBatch"> · 所属批次：{{ draftSource.quotationBatch.no }}（第 {{ draftSource.quotationBatch.index }} / {{ draftSource.quotationBatch.count }} 条）</template></small><small>{{ draftSource.quotationBatch ? '仅编辑并重新审核该单品，保留原批次关联；同批其他报价保持原状态。' : '提交后保留原单号并重新待审核。' }}</small></span><RouterLink v-if="draftSource.quotationBatch" :to="{ path: '/quotation/my-records', query: { batch: draftSource.quotationBatch.no } }">返回所属批次</RouterLink></section>
      <section v-if="reissueSource" class="draft-status-bar"><span><b>再次发起 · 原报价 {{ reissueSource }}</b><small>已带入原报价条件，可修改 SKU、物流属性和渠道；价格按当前资料重新计算，保存后生成新的报价单。</small></span></section>
      </template>

      <template v-for="p in products.slice(0,1)" :key="p.id">
        <QuotationCondition
          v-model:fob-discount="fobDiscount" :fob-discount-error="fobDiscountError"
          :commission-threshold="commissionThreshold" :commission-error="commissionError" @update:commission-threshold="commissionThreshold=$event"
          :lock-mode="!!resumeQuoteId && (!draftSource || !!draftSource.quotationBatch)" :single-only="batchCapture" :mode="fobActive ? 'fob' : quoteMode" :sku-search="skuSearch" :customer-name="customerName" :selected-customer-id="selectedCustomerId" :customers="customerOperationSettings.customers" :operation-message="customerOperation.message" :monthly-sales-estimate="monthlySalesEstimate" :attributes="quotationAttributeOptions" :logistics-attribute="p.logisticsAttribute" :invalid-fields="fobActive ? [] : displayedInvalidFields"
          :finance-pending="!financeSettingsAreHydrated()" :finance-error="financeSettingsLoadError()"
          :grades="customerGradeSettings.filter(item=>item.enabled)" :grade="selectedCustomerGrade"
          :coefficient="selectedGradeCoefficient()" :salesperson="selectedSalesperson"
          @update:mode="changeQuoteMode" @open-batch="openBatchQuotation"
          @update:sku-search="skuSearch=$event" @update:customer-name="typeCustomerName" @select-customer="selectFinanceCustomer" @update:monthly-sales-estimate="changeMonthlySalesEstimate(p,$event)" @update:grade="changeCustomerGrade"
          @query="batchShipping ? loadBatchShippingChannels() : queryProduct()" @update:logistics-attribute="changeLogisticsAttribute(p,$event)"
        />

        <p v-if="womensPricingBlock" class="womens-pricing-error" role="alert">{{ womensPricingBlock }}</p>
        <p v-if="batchCapture && queryValidationFields.length" class="batch-query-error" role="alert">{{ conditionIssues({ includeSku: true, includeCategory: false }).map(issue => issue.message).join('；') }}。填写后点击“加载渠道”。</p>
        <p v-if="batchCapture && purchaseQueryError" class="batch-query-error" role="alert">{{ purchaseQueryError }}</p>
        <FobQuotePanel :discount="Number(fobDiscount)" :initial="fobInitial" v-if="fobActive" :key="currentAuthUser.id + ':' + fobKey" :salesperson="currentSalespersonName" :ref="instance => fobPanel = instance as typeof fobPanel" :rate="fobRate" :finance-pending="financeSettingsAreLoading() || !financeSettingsAreHydrated() && !financeSettingsLoadError()" :finance-error="financeSettingsLoadError()" :policy="fobSmallOrderPolicy" @status="fobStatus=$event" @retry-finance="retryFobFinance" />
        <template v-else>
        <section v-if="draftNeedsQuery" class="live-data-notice" role="status">已恢复报价条件。点击“{{ manualMode ? (quoteMode === 'shipping-only' ? '查询代发报价' : '查询试算') : isBundleQuotation(quoteMode) ? '查询全部 SKU' : '查询商品' }}”后生成当前可用渠道，再选择需要加入报价单的渠道。</section>
        <section v-if="!draftNeedsQuery && (manualMode ? manualQueried : p.sku) && logisticsLoadState !== 'ready'" class="logistics-load-panel" :class="logisticsLoadState">
          <i></i><span><b>{{ logisticsLoadState === 'loading' ? '正在按商品条件加载物流规则' : logisticsLoadState === 'stale' ? '当前显示缓存物流规则' : logisticsLoadState === 'empty' ? '没有匹配的已发布物流渠道' : logisticsLoadState === 'error' ? '物流规则加载失败' : '物流规则待加载' }}</b><small>{{ logisticsLoadState === 'loading' ? '页面其他内容可继续查看，完成后将自动计算最低报价渠道' : logisticsLoadState === 'stale' ? '网络恢复并确认正式版本后才能保存报价' : logisticsLoadState === 'idle' ? '点击重新加载，按当前商品条件获取正式物流规则' : logisticsLoadError || p.status }}</small></span><button v-if="logisticsLoadState !== 'loading'" type="button" @click="retryQuoteLogistics">重新加载</button>
        </section>

        <ShippingEntrySwitch v-if="quoteMode === 'shipping-only' && !batchCapture" active="single" />
        <ManualQuotePanel v-if="manualMode && !batchShipping" :shipping-only="quoteMode === 'shipping-only'" :cost="manualCost" :weight="manualWeightGrams" :shipping-note="shippingNote" :error="shippingNoteError || manualPanelError" :busy="logisticsLoadState === 'loading' || savingQuotation || syncRefreshing" @update:cost="manualCost=$event" @update:weight="manualWeightGrams=$event" @update:shipping-note="shippingNote=$event" @query="queryManualQuote" />
        <section v-if="isSingleQuotation(quoteMode) && !draftNeedsQuery" class="cost-workbench">
          <CostWeightPanel :freight-warning="singleFreightWarning" :product="p" :base-weight="singleBaseWeight(p)" :packaging-weight="singlePackagingWeight(p)" :charge-weight="chargeWeight(p)" :domestic-freight="domesticFreight(p)" :purchase-tier-label="monthlySalesTierLabel()" :special-packaging-grams="specialPackagingGrams" :special-packaging-weight="specialPackagingWeightKg" :special-packaging-error="specialPackagingError" @update:special-packaging-grams="specialPackagingGrams=$event" @weight-change="normalizeRule(p)"><template #product><ProductInfoCard :product="p" :category="findPurchaseProduct(purchaseRecords,p.sku)?.category || productCategory" /></template></CostWeightPanel>
        </section>
        <section v-else-if="isBundleQuotation(quoteMode)" class="cost-workbench">
          <BundleProductCard
            :freight-warnings="bundleFreightWarnings" :items="bundleItems" :purchase-cost="bundlePurchaseCost(1)"
            :base-weight="bundleBaseWeight(1)" :packaging-weight="bundlePackagingWeight(1)" :total-weight="bundleGoodsWeight(1)" :special-packaging-grams="specialPackagingGrams" :special-packaging-weight="specialPackagingWeightKg" :special-packaging-error="specialPackagingError" @update:special-packaging-grams="specialPackagingGrams=$event" :domestic-freight="bundleDomesticFreight(1)"
            @add="addBundleItem" @remove="removeBundleItem" @query="queryBundleItem" @query-all="queryBundleItems"
            @quantity-change="updateBundleItemQuantity" @weight-change="updateBundleItemWeight"
            @tier-change="changeBundleItemTier"
          />
        </section>

        <section v-if="!draftNeedsQuery && purchaseTaxBlockReason" class="logistics-load-panel error" role="alert"><span><b v-for="issue in purchaseIssues" :key="issue">{{ issue }}</b></span></section>
        <section v-if="!draftNeedsQuery && (!manualMode || manualQueried)" class="matrix-workbench">
        <section class="matrix-mode-switcher">
          <header><div><h2><i class="section-number">03</i>{{ batchCapture ? '选择公共报价渠道' : '选择报价方式与渠道' }}</h2></div><span>快速报价支持全部国家与授权渠道，模板按当前业务员账号管理</span></header>
          <div v-if="batchCapture" class="batch-sample-bar">
            <div><strong>已选 {{ batchSize || 0 }} {{ batchShipping ? '条代发数据' : '个 SKU' }}</strong><label>{{ batchShipping ? '当前样例克重' : '当前样例 SKU' }} <select aria-label="当前样例 SKU" :value="batchSampleSku" :disabled="batchSampleSwitching || savingQuotation || !batchSkus?.length" @change="selectBatchSample(($event.target as HTMLSelectElement).value)"><option v-for="sku in batchSkus" :key="sku" :value="sku">{{ batchShipping ? shippingEntries?.find(entry => entry.id === sku)?.weight + 'g · ' + (shippingEntries?.find(entry => entry.id === sku)?.note || '第' + sku + '条') : sku }}</option></select></label><span>{{ batchSampleSwitching ? '正在读取样例…' : '切换仅影响样例预览' }}</span></div>
            <p>下方价格仅为当前样例；所选渠道应用于全部已选{{ batchShipping ? '克重' : ' SKU' }}，生成时逐项计算。</p>
            <p v-if="batchSampleError" role="alert">{{ batchSampleError }} <button type="button" :disabled="batchSampleSwitching" @click="selectBatchSample(batchSampleSku)">重试样例</button></p>
          </div>
          <nav aria-label="报价矩阵分类" :inert="batchSampleSwitching || undefined">
            <button :class="{ active:quoteMatrixMode==='common' }" :aria-pressed="quoteMatrixMode==='common'" @click="quoteMatrixMode='common'">
              <i>⚡</i><span><b>快速报价</b><small>日常或指定渠道 · 搜索国家与渠道，加入报价单</small></span><em>{{ activeCommonCountryCount }}个国家</em>
            </button>
            <button :class="{ active:quoteMatrixMode==='template' }" :aria-pressed="quoteMatrixMode==='template'" @click="quoteMatrixMode='template'">
              <i>▦</i><span><b>我的报价模板</b><small>个人常用组合 · 一键载入预设国家与渠道</small></span><em>{{ activeTemplateSnapshot ? `${templateQuoteRows.length}渠道` : '未应用' }}</em>
            </button>
          </nav>
        </section>

        <div v-show="quoteMatrixMode==='common'" class="matrix-mode-panel" :inert="batchSampleSwitching || undefined">
          <QuotationCommonMatrix :batch-sample="batchCapture" :ref="instance => commonMatrix = instance as typeof commonMatrix" :auto-load-country="hasQueriedQuotationProduct && !draftNeedsQuery && ['ready', 'empty'].includes(logisticsLoadState)" :source-pending="productQueryBusy || logisticsLoadState === 'loading' || financeSettingsAreLoading()" :source-error="logisticsLoadError || countryLoadError || financeSettingsLoadError()" :unavailable-reason="unavailableTemplateReason" :active="quoteMatrixMode==='common'"
            :user-id="currentAuthUser.id" :ensure-countries="ensureCountries" :search-channel-countries="searchChannelCountries"
            :countries="activeQuotationCountries" :quote-rows-for-country="activeComparisonRowsForCountry" :context-key="activeQuoteMatrixContextKey"
            :adopted-country="p.country" :adopted-rule="p.rule" :adopted-channel-key="p.selectedChannelKey" :adopted-carrier="p.channel" :exchange-rate="exchange.usd"
            :unit-label="isBundleQuotation(quoteMode) ? '套' : '件'" :custom-quantity="customQuoteQuantity"
            :calculate-quantity-price="calculateComparisonQuantityPrice"
            :resolve-selected-row="resolveComparisonSelection"
            @comparison-quantities-change="commonComparisonQuantities = $event"
            :preset-selection="restoredCommonSelections" :preset-version="restoredSelectionVersion"
            @preset-state-change="commonSelectionState=$event" @selection-change="updateCommonQuotes" @country-order-change="reorderCommonCountries" @quote-region-change="changeQuoteRegion(p,$event)" @adopt="useLogistics(p,$event)" @copy="copyQuoteRows"
          >
            <template #toolbar-actions><button type="button" class="save-selection-template" :disabled="!commonQuoteRows.length || logisticsLoadState !== 'ready'" @click="createTemplateFromCurrentMode">将当前清单存为模板</button></template>
          </QuotationCommonMatrix>
        </div>

        <div v-show="quoteMatrixMode==='template'" class="matrix-mode-panel" :inert="batchSampleSwitching || undefined">
          <QuotationTemplateMatrix :batch-sample="batchCapture" :ref="instance => templateWorkbench = instance as typeof templateWorkbench" :active="quoteMatrixMode==='template'"
            @selection-state-change="templateSelectionState = $event"
            :source-error="logisticsLoadError || countryLoadError || financeSettingsLoadError()"
            :source-pending="productQueryBusy || logisticsLoadState === 'loading' || financeSettingsAreLoading()"
            :ensure-countries="ensureCountries" :countries="activeQuotationCountries" :quote-rows-for-country="activeRegionalQuoteRows" :context-key="activeQuoteMatrixContextKey"
            :custom-quantity="customQuoteQuantity" :adopted-country="p.country" :adopted-rule="p.rule" :adopted-channel-key="p.selectedChannelKey" :adopted-carrier="p.channel" :exchange-rate="exchange.usd"
            :unavailable-reason="unavailableTemplateReason" :owner-name="currentSalespersonName" :owner-account="currentSalespersonAccount"
            :unit-label="isBundleQuotation(quoteMode) ? '套' : '件'"
            :draft-selection="restoredTemplateSelections" :draft-template="activeTemplateSnapshot" :draft-version="restoredSelectionVersion"
            @update:custom-quantity="customQuoteQuantity=Math.max(1,$event||1)" @selection-change="updateTemplateQuotes" @template-change="updateActiveTemplate"
            @quote-region-change="changeQuoteRegion(p,$event)" @adopt="useLogistics(p,$event)" @copy="copyQuoteRows"
          />
        </div>

        </section>

        <!-- This is inside v-for: a string ref would collect an array, even for one product. -->
        <QuotationPreviewSave :ref="instance => quotationPreview = instance as typeof quotationPreview" :initial-quantities="batchQuantities" :batch-sample="batchCapture" :batch-shipping="batchShipping" :batch-size="batchSize" :save-label="batchCapture ? `生成 ${batchSize || 0} ${batchShipping ? '条代发' : '个 SKU'}报价` : draftSource ? '保存并重新提交审核' : undefined" v-model:priority-processing="priorityProcessing" v-if="!draftNeedsQuery && (!batchShipping || manualQueried)"
          :calculate-price="calculateComparisonQuantityPrice"
          :rows="savedQuoteRows" :countries="activeQuotationCountries" :salesperson="currentSalespersonName"
          :reset-key="batchShipping ? quoteSheetResetKey + '|' + batchShippingRevision : quoteSheetResetKey"
          :context-key="`${currentAuthUser.id}|${activeQuoteMatrixContextKey}|${quoteMatrixMode}|${customQuoteQuantity}`" :source-pending="!!specialPackagingError || !!commissionError || logisticsLoadState !== 'ready' || savedQuoteRows.some(row => row.available !== false && !row.taxConfigured)" :matrix-mode-label="matrixModeLabel" :customer-name="customerName"
          :quote-mode="quoteMode" :product-name="manualMode ? quotationModeLabels[quoteMode] : isBundleQuotation(quoteMode) ? (bundleItems.filter(item=>item.sku).map(item=>item.name || item.sku).join(' + ') || '组合商品') : p.name"
          :skus="manualMode ? [quotationModeLabels[quoteMode]] : isBundleQuotation(quoteMode) ? quoteSheetBundleSkus(bundleItems) : [p.sku]"
          :sku="manualMode ? quotationModeLabels[quoteMode] : isBundleQuotation(quoteMode) ? bundleItems.filter(item=>item.sku).map(item=>item.sku).join('、') : p.sku"
          :customer-grade="selectedCustomerGrade" :commission-threshold="parseCommissionThreshold(commissionThreshold)" :coefficient="selectedGradeCoefficient()"
          :custom-quantity="customQuoteQuantity" :unit-label="isBundleQuotation(quoteMode) ? '套' : '件'" :exchange-rate="exchange.usd"
          :primary-region="quoteRegionForCountry(p.country)" :primary-country="p.country" :primary-carrier="p.channel" :primary-rule="p.rule"
          :primary-cny-price="purchaseTaxBlockReason ? 0 : finalSalePrice(p)" :primary-usd-price="purchaseTaxBlockReason ? 0 : taxResult(p.country, p.channel, salePrice(p), p.rule, p.selectedChannelKey, chargeWeight(p), isBundleQuotation(quoteMode) ? 1 : Math.max(1, p.quantity)).totalUsd"
          :block-reason="displayedSaveBlockReason" :validation-issues="displayedSaveValidationIssues" :saving="savingQuotation"
          :can-retry="canRetrySavePreparation" :retrying="retryingSavePreparation || syncRefreshing || quoteLogisticsBusy() || financeSettingsAreLoading()" @retry="retrySavePreparation" @locate-issue="locateValidationIssue" @save="attemptSave" @remove-row="removePreviewRow"
        />
        </template>
      </template>
    </main>

    <div v-if="purchaseInvoiceNotice.length" class="modal-mask" @click.self="purchaseInvoiceNotice=[]" @keydown.esc="purchaseInvoiceNotice=[]">
      <section class="modal" role="alertdialog" aria-modal="true" aria-labelledby="purchase-invoice-pending-title">
        <h2 id="purchase-invoice-pending-title">采购票点待确认，不可报价</h2>
        <p>{{ PURCHASE_INVOICE_PENDING_MESSAGE }}</p>
        <p>SKU：{{ purchaseInvoiceNotice.join('、') }}</p>
        <button type="button" class="primary" autofocus @click="purchaseInvoiceNotice=[]">我知道了</button>
      </section>
    </div>
    <div v-if="(showRule && canViewFullPricing) || showHistory" class="modal-mask" @click.self="showRule = showHistory = false">
      <section class="modal">
        <button class="modal-close" @click="showRule = showHistory = false">×</button>
        <template v-if="showRule && canViewFullPricing">
          <small>CALCULATION RULE</small><h2>报价计算规则</h2>
          <p v-if="isWomensQuotation(quoteMode) && womensPricing">女装计价：采购成本＋国内运费＋国际运费，按当前汇率折美元后乘选档基准系数，按未取整参考价选档一次；各渠道、各件数／套数分别计算。规则版本 V{{ womensPricing.version + 1 }}：{{ womensPolicyLabel(womensPricing) }}。基础售价＝综合成本×命中系数，然后沿用税费、附加费、操作费和佣金阈值流程。</p>
          <p v-if="!manualMode">当前特殊包装：{{ specialPackagingGrams || 0 }}g／票，仅增加一次。</p>
          <p>当前佣金阈值：{{ commissionThreshold || '未填写' }}。最终报价＝原最终美元报价 ÷ 佣金阈值，再按0.05美元向上取整；阈值1不调整报价。</p>
          <ol v-if="manualMode"><li><b>成本</b><span>{{ quoteMode === 'shipping-only' ? '客户自备商品，商品成本为0，无需填写成本。' : '成本价格为每件总成本，已包含的采购、国内运费等费用不再重复叠加。' }}</span></li><li><b>重量</b><span>填写克重 × 数量 ÷ 1000，作为公斤重量送入当前物流渠道；不增加普通包材或特殊包装，渠道起重、进位等计费规则照常执行。</span></li><li><b>报价</b><span>每件成本 × 数量，加该数量整票运费，再沿用客户等级、汇率、税费、附加费、公司操作费和佣金阈值规则，最终按0.05美元向上取整。</span></li></ol>
          <ol v-else><li><b>物流属性</b><span>业务员在本次报价中统一选择{{ quotationAttributeOptions.join('、') }}；系统再匹配财务授权的国家与渠道</span></li><li><b>计费重量</b><span>前台统一以整克（g）展示和输入；单品采用采购资料重量或业务员指定重量，组合 SKU 采用各商品基础重量合计，并逐件按每 50g（不足向上取整）增加 1g 普通包材；特殊包装按整票额外增加一次，不随件数或套数增加</span></li><li><b>采购成本</b><span>采购价与国内运费分别匹配：采购价缺档时沿用已有价格；国内运费按所选阶梯依次匹配源数据中已有的1件、10件、100件运费档，超出已有档位用最高档；第三档及以上采用最高运费档，不随采购价回退，按对应件数分摊，包邮为0</span></li><li><b>物流运费</b><span>计费重量按物流规则的重量费、挂号费及特殊费用计算，本期不自动拆分多个包裹</span></li><li><b>最终报价</b><span>系统按{{ isWomensQuotation(quoteMode) ? '女装金额分档系数' : '客户等级' }}计算报价，换算美元并加税费；从财务列表选择客户时再加公司操作费，按1、2、3、3以上件／套选择对应档位，每单一次、不乘数量，再按0.05美元向上取整；随后除以佣金阈值并再次向上取整到0.05美元</span></li></ol>
          <p class="modal-tip">美元价格按保存报价时的汇率快照换算，历史报价不会随新汇率自动改变。</p>
        </template>
        <template v-else>
          <small>QUOTATION HISTORY</small><h2>最近报价记录</h2>
          <div class="history"><p><b>SKU00022968 · 美国</b><span>¥58.43</span><small>管理员 · 今天 09:48</small></p><p><b>SKU00023107 · 德国</b><span>¥212.74</span><small>管理员 · 昨天 16:20</small></p><p><b>SKU00022968 · 法国</b><span>¥61.20</span><small>范国华 · 07-29 11:05</small></p></div>
        </template>
      </section>
    </div>
    <div v-if="pendingReissue" class="modal-mask draft-dialog-mask">
      <section class="modal draft-dialog" role="dialog" aria-modal="true" aria-labelledby="reissue-title">
        <h2 id="reissue-title">再次发起报价</h2>
        <p>将带入 {{ pendingReissue.no }} 的客户、{{ isManualQuotation(pendingReissue.quoteMode) ? '手填成本与重量' : 'SKU' }}、物流属性和渠道选择，并按当前资料重新计算。原报价记录保持不变。{{ draftSource ? '请先完成当前撤回报价的编辑，再次发起不会覆盖它。' : '载入后请核对并保存报价。' }}</p>
        <p v-if="reissueError" role="alert">{{ reissueError }}</p>
        <footer><button :disabled="reissueBusy" @click="keepExistingDraft">{{ draftSource ? '保留撤回编辑' : '返回当前内容' }}</button><button class="primary" :disabled="reissueBusy" @click="applyReissue">{{ reissueBusy ? '正在载入…' : '载入并再次发起' }}</button></footer>
      </section>
    </div>
    <div v-if="showDraftLeaveDialog" class="modal-mask draft-dialog-mask">
      <section class="modal draft-dialog" role="dialog" aria-modal="true" aria-labelledby="draft-leave-title">
        <small>UNSAVED CHANGES</small><h2 id="draft-leave-title">{{ draftSource ? '撤回编辑内容尚未保存' : '报价尚未保存，是否离开？' }}</h2>
        <p>{{ draftSource ? draftError || '服务器暂时无法保存当前内容，请重试后再切换模块。' : '当前输入不会自动保存。离开后这些未保存内容将丢失；可继续编辑并点击“保存报价”。' }}</p>
        <footer><button type="button" @click="cancelLeave">继续编辑</button><button type="button" class="danger" @click="discardUnsavedAndLeave">放弃未保存修改</button><button v-if="draftSource" type="button" class="primary" @click="retryLeaveAfterDraftFailure">重试并离开</button></footer>
      </section>
    </div>
    <div v-if="draftSource && showDraftConflictDialog" class="modal-mask draft-dialog-mask">
      <section class="modal draft-dialog" role="dialog" aria-modal="true" aria-labelledby="draft-conflict-title">
        <small>DRAFT CONFLICT</small><h2 id="draft-conflict-title">草稿版本发生变化</h2>
        <p>自动保存已暂停，当前输入已保留。可继续编辑后处理冲突，或选择加载服务器草稿、使用当前内容覆盖。</p>
        <footer><button type="button" @click="showDraftConflictDialog=false">继续查看当前内容</button><button type="button" :disabled="resolvingDraftConflict" @click="reloadServerDraftAfterConflict().catch(() => undefined)">加载服务器草稿</button><button type="button" class="primary" :disabled="resolvingDraftConflict" @click="overwriteServerDraftAfterConflict().catch(() => undefined)">使用当前内容覆盖</button></footer>
      </section>
    </div>
    <Transition name="toast"><div v-if="notice" class="toast">✓ {{ notice }}</div></Transition>
  </div>
</template>

<style scoped>
.womens-pricing-error{display:block;min-width:0;margin:14px 0;padding:12px 16px;border:1px solid #efc6b4;border-radius:8px;background:#fff3ed;color:#a63322;font-size:13px;line-height:1.6;white-space:normal}
.batch-sample-bar{padding:14px 20px;background:#eef7fc;border-bottom:1px solid #dbeaf4;color:#355b74}.batch-sample-bar>div{display:flex;align-items:center;flex-wrap:wrap;gap:12px 24px}.batch-sample-bar strong{font-size:14px;color:#123c57}.batch-sample-bar label{display:flex;align-items:center;gap:10px;font-size:12px}.batch-sample-bar select{min-width:160px;max-width:100%;padding:7px 12px;border:1px solid #c5dce9;border-radius:6px;background:white;color:#173b53}.batch-sample-bar span,.batch-sample-bar p{font-size:12px;color:#668296}.batch-sample-bar p{margin:10px 0 0}.batch-sample-bar [role="alert"]{color:#b5472c}.batch-sample-bar button{border:1px solid #c5dce9;border-radius:5px;background:white;padding:4px 10px;cursor:pointer}

.batch-query-error{padding:10px 14px;background:#fff3ed;border:1px solid #efc6b4;border-radius:6px;color:#a63322;font-size:13px}
.save-selection-template{display:block;margin:10px 0 10px auto;padding:9px 14px;border:1px solid #e7a13b;border-radius:7px;background:#fff6e7;color:#9b5900;font-weight:700;cursor:pointer}.save-selection-template:disabled{opacity:.45;cursor:not-allowed}
:global(body){margin:0}.jerry-app{--orange:#ff9d16;--ink:#17212b;--muted:#77818c;--line:#e4e8eb;min-height:100vh;background:#f4f6f8;color:var(--ink);font-family:Inter,"PingFang SC","Microsoft YaHei",sans-serif}.topbar{height:68px;display:flex;align-items:center;padding:0 4vw;background:#fff;border-bottom:1px solid var(--line);position:sticky;top:0;z-index:20}.brand{display:flex;align-items:center;gap:11px;margin-right:56px}.brand>span{width:39px;height:39px;display:grid;place-items:center;border-radius:10px;background:var(--orange);color:#171b20;font-size:21px;font-weight:950}.brand strong,.brand small,.top-actions small{display:block}.brand strong{font-size:17px}.brand small{font-size:8px;letter-spacing:.18em;color:#9199a2}.topbar nav{display:flex;align-items:center;gap:32px;height:100%}.topbar nav a{height:100%;display:flex;align-items:center;position:relative;color:#66717c;font-size:13px}.topbar nav a.active{color:var(--ink);font-weight:850}.topbar nav a.active:after{content:"";position:absolute;left:0;right:0;bottom:0;height:3px;background:var(--orange)}.top-actions{margin-left:auto;display:flex;align-items:center;gap:10px;font-size:12px}.top-actions small{color:#949da6}.icon-btn{border:0;background:none;color:var(--orange)}.avatar{width:35px;height:35px;display:grid;place-items:center;border-radius:50%;background:#1b2630;color:#fff;font-size:10px}.page{width:min(1560px,94vw);margin:auto;padding:34px 0 70px}.hero{display:flex;align-items:flex-end;justify-content:space-between;margin-bottom:24px}.hero p{margin:0 0 8px;color:#dc7b00;font-size:10px;font-weight:900;letter-spacing:.2em}.hero h1{margin:0 0 7px;font-size:30px}.hero>div>span{color:var(--muted);font-size:13px}.hero-stats{display:flex;align-items:center;gap:24px}.hero-stats>div{display:grid;gap:4px}.hero-stats small{color:#98a0a8;font-size:9px}.hero-stats b{font-size:12px}.hero-stats em{color:#9da5ad;font-size:9px;font-style:normal}.primary,.dark{height:40px;padding:0 20px;border:0;border-radius:7px;background:var(--orange);font-weight:850}.notice{display:grid;grid-template-columns:30px 1fr auto;gap:12px;align-items:center;padding:15px 18px;background:#fff8e9;border:1px solid #f2ddb8;border-radius:8px}.notice-icon{width:25px;height:25px;display:grid;place-items:center;border-radius:50%;background:var(--orange);font-weight:900}.notice b{font-size:12px}.notice p{display:inline;margin-left:12px;color:#776f61;font-size:11px}.notice button{border:0;background:none;color:#b36900;font-size:11px}.member-bar{display:flex;align-items:center;gap:18px;margin-top:14px;padding:12px 16px;background:#fff;border:1px solid var(--line);border-radius:8px}.member-bar>div{display:flex;align-items:center;gap:10px}.member-bar small{color:#929ba4}.member-bar select{min-width:190px;height:34px;border:1px solid #dce1e5;border-radius:6px;padding:0 10px}.member-bar>span{color:#87919b;font-size:11px}.member-bar .outline:first-of-type{margin-left:auto}.outline,.soft{height:36px;border:1px solid #dce1e5;border-radius:6px;background:#fff;padding:0 13px;font-size:11px}.toolbar{display:flex;align-items:center;gap:9px;margin:20px 0 11px}.search{width:270px;height:39px;display:flex;align-items:center;gap:8px;padding:0 12px;background:#fff;border:1px solid #dce1e5;border-radius:7px}.search input{width:100%;border:0;outline:0;font-size:11px}.toolbar>select{height:39px;border:1px solid #dce1e5;border-radius:7px;background:#fff;padding:0 12px}.batch{height:39px;display:flex;align-items:center;background:#fff;border:1px solid #dce1e5;border-radius:7px;overflow:hidden;font-size:10px}.batch>span{padding:0 10px;color:#737d86}.batch input{width:42px;height:100%;border:0;border-left:1px solid #e5e8eb;text-align:center;outline:0}.batch i{font-style:normal}.batch button{height:100%;border:0;margin-left:6px;background:#f0f3f5;font-size:10px}.toolbar .dark{margin-left:auto;background:#1b2630;color:#fff}.quote-list{background:#fff;border:1px solid var(--line);border-radius:9px;overflow:hidden;box-shadow:0 14px 35px rgba(27,38,48,.05)}.list-head{height:47px;display:flex;align-items:center;gap:18px;padding:0 18px;background:#fafbfc;border-bottom:1px solid var(--line);color:#69747e;font-size:11px}.list-head label{color:#26313a;font-weight:700}.list-head button{margin-left:auto;border:0;background:none;color:#c97600}.list-head div{margin-left:6px}.list-head div i,.status i{width:7px;height:7px;display:inline-block;border-radius:50%;background:#23ad6a;margin-right:7px}.product{border-left:3px solid transparent;border-bottom:1px solid var(--line)}.product.selected{border-left-color:var(--orange)}.product-head{min-height:70px;display:grid;grid-template-columns:18px 42px minmax(260px,1fr) auto auto auto;gap:12px;align-items:center;padding:10px 16px}.thumb{width:40px;height:40px;display:grid;place-items:center;overflow:hidden;border-radius:8px;background:linear-gradient(135deg,#eaf0f2,#cddfe0);color:#447374;font-weight:900}.thumb img{width:100%;height:100%;object-fit:cover}.product-name>input{width:100%;border:0;outline:0;background:transparent;font-weight:800}.product-name p{display:flex;gap:7px;margin:6px 0 0}.product-name code,.product-name p span{padding:3px 7px;border-radius:4px;background:#f1f3f5;color:#76818a;font-size:9px}.status{font-size:10px;color:#218a59}.status.warning{color:#b97400}.status.warning i{background:#e6a11c}.plain{height:31px;border:1px solid #e0e4e7;border-radius:5px;background:#fff;color:#66727c;font-size:10px}.remove{border:0;background:none;color:#9aa2a9;font-size:20px}.pricing{display:grid;grid-template-columns:1fr 1fr 276px;margin:0 16px 16px;border:1px solid var(--line);border-radius:7px;overflow:hidden}.panel{padding:16px}.panel+.panel{border-left:1px solid var(--line)}.panel h3{display:flex;align-items:center;gap:8px;margin:0 0 13px;font-size:11px}.panel h3 b{width:22px;height:22px;display:grid;place-items:center;border-radius:5px;background:#eef1f3;color:#6d7881;font-size:9px}.field-grid{display:grid;gap:9px}.field-grid.three{grid-template-columns:repeat(3,1fr)}.field-grid.two{grid-template-columns:repeat(2,1fr)}.field-grid .wide{grid-column:1/-1}.field-grid label{display:grid;gap:5px;color:#7b858e;font-size:9px}.field-grid input,.field-grid select{width:100%;height:33px;border:1px solid #dde2e5;border-radius:5px;padding:0 8px;background:#fff;color:#263039;font-size:11px;outline:0}.field-grid input:focus,.field-grid select:focus{border-color:#f2a029;box-shadow:0 0 0 3px rgba(255,157,22,.1)}.suffix{display:flex}.suffix input{border-radius:5px 0 0 5px}.suffix span{width:31px;height:33px;display:grid;place-items:center;border:1px solid #dde2e5;border-left:0;border-radius:0 5px 5px 0;background:#f4f6f7}.weight-summary{display:flex;align-items:center;gap:9px;margin-top:11px;padding:8px 10px;background:#f7f9fa;border-radius:5px;font-size:9px}.weight-summary b{font-size:12px}.weight-summary small{margin-left:auto;color:#98a0a8}.freight-row{display:flex;align-items:center;justify-content:space-between;margin-top:10px;padding-top:10px;border-top:1px dashed #dfe3e6;font-size:9px}.freight-row>div{display:flex;align-items:center}.freight-row>div span{margin-right:7px;color:#727d86}.freight-row>div input{width:70px;height:31px;border:1px solid #dce1e5;padding:0 7px}.freight-row button{height:31px;border:0;background:#1b2630;color:#fff;font-size:9px}.result{padding:18px;background:#1b2630;color:#fff}.result header{display:flex;justify-content:space-between}.result header span{font-size:10px}.result header small{max-width:145px;color:#9fa9b2;font-size:8px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.result>strong{display:block;margin:7px 0 14px;color:#ffad38;font-size:24px}.currencies{display:grid;grid-template-columns:1fr 1fr;gap:6px}.currencies p{display:grid;gap:2px;margin:0;padding:8px;background:#27333e;border-radius:5px}.currencies span{color:#9fa9b2;font-size:8px}.currencies b{font-size:11px}.result dl{margin:12px 0 0;padding:10px 0;border-top:1px solid #37434d;border-bottom:1px solid #37434d}.result dl div{display:flex;justify-content:space-between;margin:4px 0}.result dt{color:#9fa9b2;font-size:9px}.result dd{margin:0;font-size:10px}.green{color:#58d896}.result footer{margin-top:12px}.result footer>div{display:flex;align-items:center;justify-content:space-between;color:#aab2ba;font-size:9px}.member-margin{display:flex}.member-margin input{width:35px;height:25px;border:0;border-radius:4px 0 0 4px;text-align:center}.member-margin i{width:22px;height:25px;display:grid;place-items:center;background:#3a4650;font-style:normal}.result footer p{display:flex;justify-content:space-between;margin:10px 0 0;color:#b9c0c6;font-size:9px}.result footer p b{color:#fff;font-size:13px}.empty{padding:70px;text-align:center;color:#929ba4}.modal-mask{position:fixed;inset:0;z-index:100;display:grid;place-items:center;background:rgba(18,25,32,.5);backdrop-filter:blur(4px)}.modal{position:relative;width:min(540px,92vw);padding:32px;background:#fff;border-radius:12px;box-shadow:0 24px 70px rgba(0,0,0,.25)}.modal-close{position:absolute;right:18px;top:16px;border:0;background:none;font-size:22px}.modal>small{color:#da7b00;font-weight:800;letter-spacing:.18em}.modal h2{margin:8px 0 22px}.modal ol{display:grid;gap:10px;padding:0;list-style:none}.modal li{display:grid;grid-template-columns:90px 1fr;padding:12px;background:#f6f8f9;border-radius:6px;font-size:11px}.modal li span{color:#6e7881}.modal-tip{padding:12px;background:#fff7e8;color:#746b5d;font-size:10px;line-height:1.6}.history p{display:grid;grid-template-columns:1fr auto;gap:5px;padding:12px 0;margin:0;border-bottom:1px solid var(--line)}.history span{color:#d97900;font-weight:800}.history small{grid-column:1/-1;color:#929ba4}.toast{position:fixed;right:24px;bottom:24px;z-index:120;padding:13px 18px;border-radius:8px;background:#1b2630;color:#fff;box-shadow:0 12px 30px rgba(0,0,0,.2);font-size:11px}.toast-enter-active,.toast-leave-active{transition:.2s}.toast-enter-from,.toast-leave-to{opacity:0;transform:translateY(8px)}
@media(max-width:1100px){.topbar nav{display:none}.pricing{grid-template-columns:1fr 1fr}.result{grid-column:1/-1}.hero{align-items:flex-start;gap:20px}.hero-stats{flex-wrap:wrap;justify-content:flex-end}.member-bar>span{display:none}}
@media(max-width:760px){.page{width:94vw;padding-top:22px}.top-actions>div{display:none}.brand{margin-right:0}.hero{display:block}.hero-stats{margin-top:16px;justify-content:flex-start}.hero-stats>div{display:none}.notice{grid-template-columns:30px 1fr}.notice button{grid-column:2;text-align:left}.member-bar{flex-wrap:wrap}.member-bar .outline:first-of-type{margin-left:0}.toolbar{flex-wrap:wrap}.search{width:100%}.toolbar .dark{margin-left:0}.product-head{grid-template-columns:18px 38px 1fr auto}.status{grid-column:3}.plain{grid-column:3}.pricing{grid-template-columns:1fr}.panel+.panel{border-left:0;border-top:1px solid var(--line)}.result{grid-column:auto}.field-grid.three,.field-grid.two{grid-template-columns:repeat(2,1fr)}.list-head button{display:none}.list-head div{margin-left:auto}.weight-summary small{display:none}}
.toolbar-hint{margin-left:12px;color:#7f8992;font-size:11px}.product-head{grid-template-columns:42px minmax(260px,1fr) auto}.product-name code input{width:100px;border:0;background:transparent;color:#76818a;font:inherit}.logistics-match{margin:0 16px 18px;border:1px solid #e2e7ea;border-radius:7px;overflow:hidden}.logistics-match>header{display:flex;align-items:center;justify-content:space-between;padding:14px 16px;background:#fafbfc;border-bottom:1px solid #e5e9ec}.logistics-match h3{margin:3px 0 0;font-size:14px}.logistics-match small{color:#dc7b00;font-size:8px;font-weight:900;letter-spacing:.16em}.logistics-match>header>span{color:#7b858e;font-size:10px}.match-table{overflow:auto}.match-table table{width:100%;border-collapse:collapse}.match-table th,.match-table td{padding:10px 12px;border-bottom:1px solid #edf0f2;text-align:left;font-size:10px;white-space:nowrap}.match-table th{background:#fff;color:#7a858e}.match-table tr.adopted{background:#fff8e9}.match-table strong{color:#d87900}.match-table button{height:28px;padding:0 12px;border:0;border-radius:5px;background:#1b2630;color:#fff;font-size:9px}.match-table tr.adopted button{background:#ff9d16;color:#17212b}.rank{width:22px;height:22px;display:grid;place-items:center;border-radius:50%;background:#eef1f3}.match-table tr:first-child .rank{background:#ff9d16;color:#17212b}.no-match{padding:30px;text-align:center;color:#8a949d;font-size:11px}
.source-note{margin:-4px 0 10px;padding:7px 9px;border-radius:5px;background:#eef7f9;color:#52727a;font-size:9px}.field-grid input:disabled,.field-grid select:disabled{background:#f3f5f6;color:#65717b;cursor:not-allowed}
.match-pagination{display:flex;align-items:center;justify-content:flex-end;gap:5px;padding:10px 12px;background:#fafbfc;border-top:1px solid #e5e9ec}.match-pagination span{margin:0 6px;color:#7b858e;font-size:9px}.match-pagination select{height:28px;border:1px solid #dce1e5;border-radius:4px;background:#fff}.match-pagination button{min-width:30px;height:28px;padding:0 8px;border:1px solid #dce1e5;border-radius:4px;background:#fff;color:#56616b;font-size:9px}.match-pagination button.active{border-color:#ff9d16;background:#ff9d16;color:#17212b;font-weight:800}.match-pagination button:disabled{opacity:.4;cursor:not-allowed}
.match-actions{display:flex;align-items:center;gap:10px}.match-actions>span{color:#7b858e;font-size:10px}.match-actions label{display:flex;align-items:center;gap:5px;color:#58636d;font-size:10px}.match-actions input{width:58px;height:30px;border:1px solid #cfd8cf;border-radius:4px;padding:0 7px;background:#fff;text-align:center}.match-actions button{height:31px;padding:0 14px;border:0;border-radius:5px;background:#2f6f3e;color:#fff;font-size:10px;font-weight:800}.excel-matrix table{table-layout:fixed}.excel-matrix th{border:1px solid #aebda8;background:#cfe3c1;color:#1e2c1c;text-align:center;font-size:11px}.excel-matrix td{border:1px solid #d5ddd2;text-align:center;font-size:11px}.excel-matrix th:nth-child(1){width:12%}.excel-matrix th:nth-child(2){width:34%}.excel-matrix th:nth-child(n+3):nth-child(-n+6){width:11%}.excel-matrix th:last-child{width:10%}.excel-matrix td:nth-child(2){text-align:left;white-space:normal}.excel-matrix td:nth-child(2) b,.excel-matrix td:nth-child(2) small{display:block}.excel-matrix td:nth-child(2) small{margin-top:3px;color:#8b958d;font-size:8px}.excel-matrix td:nth-child(n+3):nth-child(-n+6){font-weight:800;font-variant-numeric:tabular-nums}.excel-matrix .custom-price{background:#eff8e8;color:#236332}.excel-matrix tr.adopted{background:#fff7df}
.result{background:#17232d;color:#f5f8fa;border-left:1px solid #0f1921}.result header span{color:#f3f7fa;font-weight:800}.result header small{color:#a7b5c0}.result>strong{color:#ffab32;font-size:28px}.currencies{grid-template-columns:1fr}.currencies p{padding:11px 12px;background:#263743;border:1px solid #405765;box-shadow:inset 3px 0 #2f9ed1}.currencies span{color:#b7c7d1;font-size:9px}.currencies b{color:#ffffff;font-size:22px;font-weight:900;letter-spacing:.02em}.result dl{border-color:#34434e}.result dt{color:#a5b2bc}.result dd{color:#ffffff;font-weight:800}.result .green{color:#54d698}.result footer>div{color:#adb9c2}.result footer p{color:#b4c0c8}.result footer p b{color:#ffffff}.member-margin input{background:#eef3f6;color:#24333e}.member-margin i{background:#354652;color:#dbe5eb}
.member-bar{flex-wrap:wrap}.member-bar>div+div{padding-left:18px;border-left:1px solid #e1e6e9}.original-price{margin:-8px 0 10px;color:#aebbc4;font-size:9px;text-decoration:none}.result>strong+.original-price{display:block}.result>strong+.original-price::first-line{color:#aebbc4}
.fee-detail{color:#455560}.fee-detail small{display:block;margin-top:3px;color:#87939c;font-size:8px}
.product-name p{flex-wrap:wrap}.product-name p .shipping-mark{background:#fff0d8;color:#a35e00;font-weight:800}
.quote-conditions{margin:14px 0 12px;padding:15px 16px;border:1px solid #e0e5e9;border-top:3px solid var(--orange);border-radius:9px;background:#fff;box-shadow:0 8px 24px rgba(25,38,49,.045)}.quote-conditions>header{display:flex;align-items:center;justify-content:space-between;gap:18px;margin-bottom:13px;padding-bottom:11px;border-bottom:1px solid #edf0f2}.quote-conditions>header>div{display:grid;gap:3px}.quote-conditions>header b{font-size:13px}.quote-conditions>header span{color:#8b959e;font-size:9px}.quote-conditions>header p{display:flex;align-items:center;gap:8px;margin:0}.quote-conditions>header p strong{font-size:11px}.quote-conditions>header p small{padding:3px 7px;border-radius:10px;background:#eef6f1;color:#258155;font-size:8px}.condition-grid{display:grid;grid-template-columns:minmax(250px,1.35fr) repeat(4,minmax(145px,1fr));gap:10px}.condition-grid>label{display:grid;align-content:start;gap:5px;min-width:0;color:#69757f;font-size:9px}.condition-grid select,.condition-grid input{width:100%;height:36px;box-sizing:border-box;border:1px solid #d9e0e5;border-radius:6px;background:#fff;padding:0 9px;color:#26323b;font-size:11px;outline:0}.condition-grid select:focus,.condition-grid input:focus{border-color:#f2a029;box-shadow:0 0 0 3px rgba(255,157,22,.1)}.condition-grid label>small{color:#a16a1c;font-size:8px}.sku-condition>div{position:relative;display:flex}.sku-condition i{position:absolute;left:10px;top:50%;transform:translateY(-50%);color:#73808a;font-style:normal}.sku-condition input{padding-left:29px}.condition-actions{display:flex;align-items:center;justify-content:flex-end;gap:15px;margin-top:13px;padding-top:12px;border-top:1px solid #edf0f2}.condition-actions span{color:#8b959e;font-size:9px}.condition-actions button{height:36px;min-width:110px;background:#1b2630;color:#fff;font-size:10px}@media(max-width:1180px){.condition-grid{grid-template-columns:repeat(3,minmax(0,1fr))}.sku-condition{grid-column:span 2}}@media(max-width:760px){.quote-conditions>header{align-items:flex-start;flex-direction:column}.quote-conditions>header p{flex-wrap:wrap}.condition-grid{grid-template-columns:1fr 1fr}.sku-condition{grid-column:1/-1}.condition-actions{justify-content:space-between}}@media(max-width:520px){.condition-grid{grid-template-columns:1fr}.sku-condition{grid-column:auto}.condition-actions{align-items:stretch;flex-direction:column}.condition-actions button{width:100%}}
.quotation-page{width:min(1440px,94vw);display:grid;gap:24px;margin:0 auto;padding:28px 0 72px}.workflow{display:flex;align-items:center;justify-content:center;gap:13px;padding:12px 18px;border:1px solid #e4e9ee;border-radius:10px;background:#fff;box-shadow:0 5px 18px rgba(17,24,39,.035);color:#78848e;font-size:11px}.workflow span{display:flex;align-items:center;gap:7px;white-space:nowrap}.workflow span i{width:22px;height:22px;display:grid;place-items:center;border-radius:50%;background:#eef2f5;color:#6e7a84;font-size:9px;font-style:normal;font-weight:800}.workflow .active{color:#9e5c00;font-weight:800}.workflow .active i{background:#ff9900;color:#17212b}.workflow b{color:#c5cdd4;font-weight:400}.cost-workbench{display:grid;gap:24px;min-width:0}.modal{font-size:13px}.toast{font-size:12px}@media(max-width:1180px){.workflow{justify-content:flex-start;overflow-x:auto}}@media(max-width:680px){.quotation-page{width:94vw;gap:16px;padding-top:18px}.workflow{display:none}}
.matrix-mode-switcher{overflow:hidden;border:1px solid #dfe6eb;border-radius:12px;background:#fff;box-shadow:0 10px 28px rgba(20,34,45,.05)}.matrix-mode-switcher>header{display:flex;align-items:center;justify-content:space-between;gap:18px;padding:18px 21px;border-bottom:1px solid #e5eaee}.matrix-mode-switcher>header p{margin:0 0 4px;color:#d97800;font-size:9px;font-weight:900;letter-spacing:.15em}.matrix-mode-switcher>header h2{margin:0;font-size:19px}.matrix-mode-switcher>header>span{color:#77848e;font-size:10px}.matrix-mode-switcher>nav{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px;padding:14px 18px;background:#f7f9fb}.matrix-mode-switcher>nav button{display:flex;align-items:center;gap:11px;min-height:66px;padding:11px 13px;border:1px solid #dce4e9;border-radius:9px;background:#fff;color:#17232d;text-align:left;cursor:pointer}.matrix-mode-switcher>nav button.active{border-color:#ff9700;background:#fff6e8;box-shadow:inset 3px 0 #ff9700,0 0 0 2px rgba(255,151,0,.06)}.matrix-mode-switcher>nav button>i{width:36px;height:36px;display:grid;place-items:center;flex:0 0 36px;border-radius:9px;background:#f0f3f5;color:#d77900;font-size:16px;font-style:normal}.matrix-mode-switcher>nav button.active>i{background:#ffedd0}.matrix-mode-switcher>nav button>span{display:grid;gap:3px;min-width:0}.matrix-mode-switcher>nav button b{font-size:13px}.matrix-mode-switcher>nav button small{overflow:hidden;color:#77848e;font-size:9px;text-overflow:ellipsis;white-space:nowrap}.matrix-mode-switcher>nav button em{margin-left:auto;padding:5px 8px;border-radius:12px;background:#f0f3f5;color:#65737e;font-size:9px;font-style:normal;white-space:nowrap}.matrix-mode-switcher>nav button.active em{background:#ff9700;color:#fff}.matrix-mode-panel{min-width:0}@media(max-width:1000px){.matrix-mode-switcher>nav{grid-template-columns:1fr 1fr}}@media(max-width:760px){.matrix-mode-switcher>header{align-items:flex-start;flex-direction:column}.matrix-mode-switcher>nav{grid-template-columns:1fr}.matrix-mode-switcher>nav button small{white-space:normal}}
.logistics-load-panel{display:flex;align-items:center;gap:12px;padding:14px 17px;border:1px solid #dce6eb;border-left:4px solid #ff9700;border-radius:10px;background:#fff}.logistics-load-panel>i{width:20px;height:20px;flex:0 0 20px;border:3px solid #ffe2b8;border-top-color:#ff9700;border-radius:50%;animation:quote-logistics-spin .8s linear infinite}.logistics-load-panel>span{display:grid;gap:3px}.logistics-load-panel small{color:#77858f;font-size:9px}.logistics-load-panel>button{height:32px;margin-left:auto;padding:0 12px;border:1px solid #df9121;border-radius:6px;background:#fff;color:#a75b00;font-size:9px;font-weight:800}.logistics-load-panel.stale,.logistics-load-panel.empty{border-left-color:#e2a223;background:#fffaf1}.logistics-load-panel.error{border-left-color:#cc5143;background:#fff8f7}.logistics-load-panel:not(.loading)>i{border:0;background:#e69a1a;animation:none}.logistics-load-panel.error>i{background:#cc5143}@keyframes quote-logistics-spin{to{transform:rotate(360deg)}}
.draft-status-bar{display:flex;align-items:center;gap:12px;padding:12px 16px;border:1px solid #dce5ea;border-left:4px solid #6d8da0;border-radius:9px;background:#fff}.draft-status-bar>i{width:24px;height:24px;display:grid;place-items:center;border-radius:50%;background:#eaf0f4;color:#496575;font-style:normal;font-weight:900}.draft-status-bar>span{display:grid;gap:3px;min-width:0}.draft-status-bar b{font-size:11px}.draft-status-bar small{color:#7d8992;font-size:9px}.draft-status-bar>button{height:30px;margin-left:auto;padding:0 11px;border:1px solid #d5dde2;border-radius:6px;background:#fff;color:#5e6e78;font-size:9px;font-weight:800}.draft-status-bar>button+button{margin-left:0}.draft-status-bar.saved{border-left-color:#2a9360}.draft-status-bar.saved>i{background:#e5f5ec;color:#278657}.draft-status-bar.dirty,.draft-status-bar.saving{border-left-color:#e69a1a}.draft-status-bar.error,.draft-status-bar.conflict{border-left-color:#ce4e43;background:#fff9f8}.draft-status-bar.error>i,.draft-status-bar.conflict>i{background:#ffe9e6;color:#bd4037}.draft-dialog-mask{z-index:140}.draft-dialog{width:min(560px,92vw)}.draft-dialog>p{color:#66747e;line-height:1.7}.draft-dialog>footer{display:flex;justify-content:flex-end;gap:9px;margin-top:24px}.draft-dialog>footer button{height:36px;padding:0 14px;border:1px solid #d7dfe4;border-radius:7px;background:#fff;color:#53616c;font-size:10px;font-weight:800}.draft-dialog>footer button.primary{border-color:#17232d;background:#17232d;color:#fff}.draft-dialog>footer button.danger{border-color:#e5b9b5;color:#bd443b}@media(max-width:680px){.draft-status-bar{align-items:flex-start;flex-wrap:wrap}.draft-status-bar>span{width:calc(100% - 40px)}.draft-status-bar>button{margin-left:36px}.draft-dialog>footer{align-items:stretch;flex-direction:column}}
.live-data-notice{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:14px 18px;border:1px solid #efc77d;border-radius:10px;background:#fff8ea;color:#784900;font-size:13px}.live-data-notice button{flex-shrink:0;padding:8px 14px;border:1px solid #d99127;border-radius:6px;background:#fff;color:#784900;cursor:pointer}
</style>

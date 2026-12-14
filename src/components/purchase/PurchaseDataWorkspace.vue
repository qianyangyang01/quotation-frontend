<script setup lang="ts">
import FobInvoiceFields from './FobInvoiceFields.vue'
import LegacyPurchasePrices from './LegacyPurchasePrices.vue'
import DateRangePicker from '@/components/DateRangePicker.vue'
import ShimoSyncPanel from './ShimoSyncPanel.vue'
import { legacyUntaxedUnitPrice, legacyAutoTaxPrice, withLegacyAutoTax } from '@/data/legacyPurchasePricing'
import type { PasteSavedCounts } from '@/services/purchasePaste'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { deletePurchaseProduct, loadPurchaseDeletionCheck, loadPurchaseProduct, loadPurchaseStats, normalizePurchaseRecord, promotePurchaseProduct, purchaseFreightChoices, purchaseQuoteBlockingMessage, purchaseSourceLabel, setPurchaseProductCatalogState, upsertPurchaseProducts, type PurchaseDeletionCheck, type PurchaseProductRecord } from '@/data/purchaseStore'
import { cancelPurchaseImportJob, confirmPurchaseImportJob, createPurchaseImportJob, loadPurchaseImportDuplicateGroups, loadPurchaseImportJob, loadPurchaseImportJobs, loadPurchaseImportRows, purchaseImportErrorsUrl, retryPurchaseImportJob, rollbackPurchaseImportJob, uploadPurchaseImagePart, type PurchaseImportDuplicateGroup, type PurchaseImportJob, type PurchaseImportProfile, type PurchaseImportRowView } from '@/services/purchaseAsyncImports'
import { didPurchaseImportDataChange, shouldPollPurchaseImportJobs, shouldRefreshPurchaseImportDetails } from '@/services/purchaseImportPolling'
import { purchaseImportConfirmationState } from '@/services/purchaseImportConfirmation'
import { createPurchaseImportTaskRequests } from '@/services/purchaseImportTaskRequests'
import { checkPurchaseImportRemoval, deletePurchaseImportTask, archivePurchaseImportTask, restorePurchaseImportTask, type PurchaseImportRemovalCheck } from '@/services/purchaseAsyncImports'
import { preparePurchaseWorkbookTextOnly } from '@/services/purchaseWorkbookTextOnlyClient'
import SupplierRecordsPanel from './SupplierRecordsPanel.vue'
import PurchaseCategoryBadge from './PurchaseCategoryBadge.vue'
import { validateSpecialInvoice } from '@/data/purchaseSpecialInvoice'
import PurchasePasteDialog from './PurchasePasteDialog.vue'
import FobPasteDialog from './FobPasteDialog.vue'
import FobPurchaseEntry from './FobPurchaseEntry.vue'
import FobCatalogRow from './FobCatalogRow.vue'
import FobCatalogDetail from './FobCatalogDetail.vue'
import { loadPurchaseCatalogPage, purchaseCatalogExportUrl, type PurchaseCatalogRecord, type FobCatalogRecord } from '@/services/purchaseCatalog'
import { canMaintainFob } from '@/data/fobAccess'
import PurchaseHistoryDialog from './PurchaseHistoryDialog.vue'
import PurchaseSalesPanel from './PurchaseSalesPanel.vue'
import PurchaseRankingsPanel from './PurchaseRankingsPanel.vue'
import { updatePurchaseProduct } from '@/services/purchaseHistory'
import { forceDeletePurchaseProduct } from '@/services/purchaseForceDeletion'
import { currentAuthUser, hasPermission } from '@/data/authStore'

const historySku = ref('')
const salesRefreshKey = ref(0)
async function editSalesSku(sku: string) {
  try { openEditor(await loadPurchaseProduct(sku)) }
  catch (error) { toast(error instanceof Error ? error.message : '采购资料读取失败') }
}

const showPasteDialog = ref(false)
const showFobPasteDialog = ref(false)
const showUnifiedPasteDialog = ref(false)
const fobLookupSku = ref('')
const fobDetail = ref<FobCatalogRecord | null>(null)
function openFob(sku = '') { fobLookupSku.value = sku; showFobPasteDialog.value = true }
function fobPasteSaved(counts: PasteSavedCounts) { toast(`FOB资料：新增${counts.added}条，更新${counts.updated}条，无变化${counts.unchanged}条，同批重复跳过${counts.skipped}条`); void reload() }
function pasteSaved(counts: PasteSavedCounts) { toast(`采购资料：新增${counts.added}条，更新${counts.updated}条，无变化${counts.unchanged}条，同批重复跳过${counts.skipped}条`); reload() }

const TEMPLATE_URL = '/templates/米莱诺采购产品标准导入模板-新版.xlsx'
const records = ref<PurchaseCatalogRecord[]>([])
const loading = ref(true)
const search = ref('')
const dateFrom = ref('')
const dateTo = ref('')
const dateRangeError = computed(() => dateFrom.value && dateTo.value && dateFrom.value > dateTo.value ? '报价开始日期不能晚于结束日期' : '')
const hasFilters = computed(() => Boolean(search.value.trim() || dateFrom.value || dateTo.value))
const exportUrl = computed(() => purchaseCatalogExportUrl(search.value.trim(), { dateFrom: dateFrom.value, dateTo: dateTo.value }))
const detail = ref<PurchaseProductRecord | null>(null)
const editor = ref<PurchaseProductRecord | null>(null)
const editingOriginalSku = ref('')
const editorSaving = ref(false)
const notice = ref('')
const previewImage = ref<{ src: string; title: string } | null>(null)
const showSupplierRecords = ref(false)
const currentPage = ref(1)
const pageSize = ref(10)
const totalRecords = ref(0)
const serverTotalPages = ref(1)
const purchaseStats = ref({ total:0, ready:0, pending:0, generatedSku:0 })
const asyncFileInput = ref<HTMLInputElement | null>(null)
const legacyFileInput = ref<HTMLInputElement | null>(null)
const imagePartInput = ref<HTMLInputElement | null>(null)
const asyncUploading = ref(false)
const uploadProgress = ref({fileName:'',originalSize:0,size:0,loaded:0,percent:0,bytesPerSecond:0,stage:'',removedMediaCount:0,reductionPercent:0,profile:'standard' as PurchaseImportProfile})
let cancelActiveUpload:(()=>void)|null=null
const imageUploading = ref(false)
const showTaskCenter = ref(false)
const importJobs = ref<PurchaseImportJob[]>([])
const jobPage = ref(0)
const jobTotalPages = ref(0)
const jobTotal = ref(0)
const archivedJobs = ref(false)
const jobListLoading = ref(false)
const taskMaintenanceBusy = ref(false)
const removalTarget = ref<{job:PurchaseImportJob;check:PurchaseImportRemovalCheck}|null>(null)
let jobListRequest = 0
const activeJob = ref<PurchaseImportJob | null>(null)
const taskDetailLoading = ref(false)
const taskRequests = createPurchaseImportTaskRequests()
const activeRows = ref<PurchaseImportRowView[]>([])
const activeDuplicateGroups = ref<PurchaseImportDuplicateGroup[]>([])
const asyncDuplicateSelections = ref<Record<string,{sourceSheet:string;sourceRow:number}>>({})
const activeRowStatus = ref('error')
const activeRowPage = ref(0)
const activeRowTotalPages = ref(0)
const activeRowTotal = ref(0)
const imagePartNumber = ref(1)
const pendingJobAction = ref<'confirm'|'retry'|'cancel'|'rollback'|null>(null)
const deleteTarget = ref<PurchaseProductRecord | null>(null)
const deleteCheck = ref<PurchaseDeletionCheck | null>(null)
const deleteConfirmation = ref('')
const forceDelete = ref(false)
const deleteError = ref('')
const canForceDelete = computed(() => currentAuthUser.value.status === 'enabled' && currentAuthUser.value.role === 'super_admin' && hasPermission('purchase'))
const catalogAction = ref<{ record:PurchaseProductRecord;state:'ready'|'disabled' } | null>(null)
const productActionBusy = ref(false)
let jobPollTimer = 0

const filtered = computed(() => records.value)
const readyCount = computed(() => purchaseStats.value.ready)
const pendingCount = computed(() => purchaseStats.value.pending)
const tieredCount = computed(() => records.value.filter(item => (item.dataSource === 'fob' ? item.parsed?.priceTiers.length ?? 0 : item.priceTiers.length) > 1).length)
const totalPages = computed(() => Math.max(1, serverTotalPages.value))
const pageStart = computed(() => totalRecords.value ? (currentPage.value - 1) * pageSize.value : 0)
const pageEnd = computed(() => Math.min(pageStart.value + records.value.length, totalRecords.value))
const pagedRecords = computed(() => records.value)
const deleteConfirmationMatches = computed(() => deleteTarget.value != null && deleteConfirmation.value.trim().toUpperCase() === deleteTarget.value.sku)
const activeConfirmation = computed(() => purchaseImportConfirmationState(activeJob.value, activeDuplicateGroups.value, asyncDuplicateSelections.value))
const activeContinuation = computed(() => activeConfirmation.value.continuation)
const visiblePages = computed<(number | 'ellipsis-start' | 'ellipsis-end')[]>(() => {
  const total = totalPages.value
  if (total <= 7) return Array.from({ length: total }, (_, index) => index + 1)
  const start = Math.max(2, currentPage.value - 2)
  const end = Math.min(total - 1, currentPage.value + 2)
  const pages: (number | 'ellipsis-start' | 'ellipsis-end')[] = [1]
  if (start > 2) pages.push('ellipsis-start')
  for (let page = start; page <= end; page += 1) pages.push(page)
  if (end < total - 1) pages.push('ellipsis-end')
  pages.push(total)
  return pages
})

let searchTimer=0
let pageRequest=0
let pageAbort:AbortController|null=null
let statsRequest=0
let statsAbort:AbortController|null=null
let statsTimer=0
let pendingPage:{key:string;request:Promise<void>}|null=null
function invalidatePage(){pageRequest++;pageAbort?.abort()}
watch([search,dateFrom,dateTo], () => { invalidatePage();loading.value=true;currentPage.value = 1;window.clearTimeout(searchTimer);searchTimer=window.setTimeout(()=>void reload(false),250) })
watch(pageSize, () => { currentPage.value = 1;void reload(false) })
watch(totalPages, total => {
  if (currentPage.value > total) currentPage.value = total
})

function goToPage(page: number) {
  currentPage.value = Math.min(Math.max(page, 1), totalPages.value)
  void reload(false)
}
function resetFilters() {
  search.value = ''
  dateFrom.value = ''
  dateTo.value = ''
  currentPage.value = 1
}

async function refreshStats(){
  salesRefreshKey.value++
  const request=++statsRequest
  statsAbort?.abort();const controller=new AbortController();statsAbort=controller
  try{const stats=await loadPurchaseStats(controller.signal);if(request===statsRequest)purchaseStats.value=stats}
  catch(error){if(!controller.signal.aborted&&request===statsRequest)toast(error instanceof Error?error.message:'采购统计读取失败')}
}
function reload(refreshStatistics=true):Promise<void>{
  const key=JSON.stringify([search.value.trim(),dateFrom.value,dateTo.value,currentPage.value,pageSize.value])
  // Share only an active read in this component. Mutations always force a fresh read.
  if(!refreshStatistics&&pendingPage?.key===key&&!pageAbort?.signal.aborted)return pendingPage.request
  const request=readPage(refreshStatistics)
  pendingPage={key,request}
  void request.finally(()=>{if(pendingPage?.request===request)pendingPage=null})
  return request
}
async function readPage(refreshStatistics:boolean) {
  window.clearTimeout(searchTimer)
  invalidatePage();const request=pageRequest
  const controller=new AbortController();pageAbort=controller
  loading.value = true
  if(refreshStatistics)void refreshStats()
  if(dateRangeError.value){records.value=[];totalRecords.value=0;serverTotalPages.value=1;loading.value=false;return}
  try {
    const page=await loadPurchaseCatalogPage(search.value.trim(),currentPage.value-1,pageSize.value,controller.signal,{dateFrom:dateFrom.value,dateTo:dateTo.value})
    if(request!==pageRequest)return
    if(currentPage.value>Math.max(1,page.totalPages)){currentPage.value=Math.max(1,page.totalPages);void reload(false);return}
    records.value=page.items;totalRecords.value=page.total;serverTotalPages.value=page.totalPages
  }
  catch (error) { if(!controller.signal.aborted&&request===pageRequest){records.value=[];totalRecords.value=0;serverTotalPages.value=1;toast(error instanceof Error ? error.message : '采购数据读取失败')} }
  finally { if(request===pageRequest)loading.value = false }
}
onMounted(() => { void reload();statsTimer=window.setInterval(()=>{if(!document.hidden)void refreshStats()},60000) })
onUnmounted(() => { stopJobPolling();window.clearTimeout(searchTimer);window.clearInterval(statsTimer);invalidatePage();statsRequest++;statsAbort?.abort() })

watch(showTaskCenter, open => {
  if (open) {
    void refreshImportJobs()
    startJobPolling()
  } else stopJobPolling()
})

const jobStatusLabel:Record<string,string>={queued:'排队中',parsing:'解析校验中',ready:'待确认', 'import-queued':'等待入库',importing:'批量入库中',completed:'已完成','completed-with-errors':'部分完成',failed:'失败',cancelled:'已取消','rollback-queued':'等待回滚','rolling-back':'回滚中','rolled-back':'已回滚'}
const jobPhaseLabel:Record<string,string>={queued:'排队',parsing:'文本解析',ready:'待确认','import-queued':'等待入库',images:'图片处理',importing:'数据入库',completed:'完成',failed:'失败',cancelled:'已取消','rollback-queued':'等待回滚','rolling-back':'回滚中','rolled-back':'已回滚'}
function importJobStatuses(){return [activeJob.value?.status,...importJobs.value.map(job=>job.status)]}
function startJobPolling(){stopJobPolling();jobPollTimer=window.setInterval(()=>{if(shouldPollPurchaseImportJobs(showTaskCenter.value,importJobStatuses()))void refreshImportJobs()},2000)}
function stopJobPolling(){window.clearInterval(jobPollTimer);jobPollTimer=0}
async function refreshImportJobs(refreshDetails=false){
  const request=++jobListRequest
  jobListLoading.value=true
  try{
    const page=await loadPurchaseImportJobs(jobPage.value,20,archivedJobs.value)
    if(request!==jobListRequest)return
    if(jobPage.value>0&&jobPage.value>=page.totalPages){jobPage.value=Math.max(0,page.totalPages-1);await refreshImportJobs(refreshDetails);return}
    importJobs.value=page.content;jobTotal.value=page.totalElements;jobTotalPages.value=page.totalPages
    if(!activeJob.value)return
    const {id,status:previousStatus}=activeJob.value
    let nextStatus=previousStatus
    const applied=await taskRequests.read('detail',id,()=>loadPurchaseImportJob(id),fresh=>{activeJob.value=fresh;nextStatus=fresh.status;if(previousStatus!==fresh.status&&fresh.status!=='ready')pendingJobAction.value=null})
    if(!applied){if(refreshDetails&&activeJob.value?.id===id)await Promise.all([refreshDuplicateGroups(),refreshJobRows()]);return}
    if(shouldRefreshPurchaseImportDetails(previousStatus,nextStatus,refreshDetails))await Promise.all([refreshDuplicateGroups(),refreshJobRows()])
    if(didPurchaseImportDataChange(previousStatus,nextStatus))await reload()
  }catch(error){if(request===jobListRequest)toast(error instanceof Error?error.message:'导入任务读取失败，请重试')}
  finally{if(request===jobListRequest)jobListLoading.value=false}
}
function clearActiveJob(){taskRequests.select('');activeJob.value=null;activeRows.value=[];activeDuplicateGroups.value=[];pendingJobAction.value=null;taskDetailLoading.value=false}
function changeJobList(archived:boolean,page=0){
  if(taskMaintenanceBusy.value)return
  archivedJobs.value=archived;jobPage.value=page;clearActiveJob();void refreshImportJobs()
}
async function requestTaskRemoval(job:PurchaseImportJob){
  taskMaintenanceBusy.value=true
  try{const check=await checkPurchaseImportRemoval(job.id);removalTarget.value={job,check}}
  catch(error){toast(error instanceof Error?error.message:'任务删除检查失败')}
  finally{taskMaintenanceBusy.value=false}
}
async function removeTask(){
  const target=removalTarget.value
  if(!target||taskMaintenanceBusy.value||target.check.action==='blocked')return
  taskMaintenanceBusy.value=true
  try{
    if(target.check.action==='archive')await archivePurchaseImportTask(target.job.id)
    else await deletePurchaseImportTask(target.job.id)
    if(activeJob.value?.id===target.job.id)clearActiveJob()
    removalTarget.value=null;await refreshImportJobs()
    toast(target.check.action==='archive'?'任务已移入已归档，商品和续传记录保留':'未入库任务已删除，采购商品不变')
  }catch(error){removalTarget.value=null;await refreshImportJobs(true);toast(error instanceof Error?error.message:'任务整理失败，请刷新后重试')}
  finally{taskMaintenanceBusy.value=false}
}
async function restoreTask(job:PurchaseImportJob){
  if(taskMaintenanceBusy.value)return
  taskMaintenanceBusy.value=true
  try{await restorePurchaseImportTask(job.id);if(activeJob.value?.id===job.id)clearActiveJob();await refreshImportJobs();toast('已恢复，可在当前任务中查看和继续操作')}
  catch(error){toast(error instanceof Error?error.message:'任务恢复失败')}
  finally{taskMaintenanceBusy.value=false}
}
async function selectImportJob(job:PurchaseImportJob){
  taskRequests.select(job.id);activeJob.value=null;taskDetailLoading.value=true;pendingJobAction.value=null
  activeDuplicateGroups.value=[];activeRows.value=[];asyncDuplicateSelections.value={};activeRowStatus.value='error';activeRowPage.value=0;activeRowTotalPages.value=0;activeRowTotal.value=0
  try{
    const applied=await taskRequests.read('detail',job.id,()=>loadPurchaseImportJob(job.id),fresh=>{activeJob.value=fresh;taskDetailLoading.value=false})
    if(applied)await Promise.all([refreshJobRows(),refreshDuplicateGroups()])
  }catch(error){taskDetailLoading.value=false;toast(error instanceof Error?error.message:'任务读取失败')}
}
async function refreshJobRows(pageNumber=0){
  if(!activeJob.value)return
  const id=activeJob.value.id;const status=activeRowStatus.value
  await taskRequests.read('rows',id,()=>loadPurchaseImportRows(id,status,pageNumber,50),page=>{activeRows.value=page.content;activeRowPage.value=page.number;activeRowTotalPages.value=page.totalPages;activeRowTotal.value=page.totalElements})
}
async function refreshDuplicateGroups(){
  if(!activeJob.value){activeDuplicateGroups.value=[];return}
  const {id,status}=activeJob.value
  await taskRequests.read('duplicates',id,()=>status==='ready'?loadPurchaseImportDuplicateGroups(id):Promise.resolve([]),groups=>{activeDuplicateGroups.value=groups})
}
async function chooseAsyncWorkbook(event:Event,profile:PurchaseImportProfile='standard'){
  const input=event.target as HTMLInputElement;const file=input.files?.[0];if(!file)return
  asyncUploading.value=true
  uploadProgress.value={fileName:file.name,originalSize:file.size,size:file.size,loaded:0,percent:0,bytesPerSecond:0,stage:profile==='legacy-2026'?'正在检查旧数据工作簿':'正在上传表格',removedMediaCount:0,reductionPercent:0,profile}
  try{
    let uploadFile=file
    let metadata:{importProfile:PurchaseImportProfile;originalSizeBytes?:number;removedMediaCount?:number}={importProfile:profile}
    if(profile==='legacy-2026'){
      const preparation=preparePurchaseWorkbookTextOnly(file,progress=>{uploadProgress.value={...uploadProgress.value,stage:progress.stage,percent:progress.percent}})
      cancelActiveUpload=preparation.cancel
      const prepared=await preparation.promise
      uploadFile=new File([prepared.blob],file.name,{type:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',lastModified:file.lastModified})
      metadata={importProfile:profile,originalSizeBytes:prepared.originalSizeBytes,removedMediaCount:prepared.removedMediaCount}
      uploadProgress.value={...uploadProgress.value,size:prepared.optimizedSizeBytes,loaded:0,percent:0,stage:'正在上传无图旧数据',removedMediaCount:prepared.removedMediaCount,reductionPercent:prepared.reductionPercent}
    }
    const upload=createPurchaseImportJob(uploadFile,metadata,progress=>{uploadProgress.value={...uploadProgress.value,...progress,stage:progress.percent>=100?'正在创建任务':profile==='legacy-2026'?'正在上传无图旧数据':'正在上传表格'}})
    cancelActiveUpload=upload.cancel
    const uploadedJob=await upload.promise
    archivedJobs.value=false;jobPage.value=0
    taskRequests.select(uploadedJob.id);activeJob.value=uploadedJob;taskDetailLoading.value=false
    activeDuplicateGroups.value=[];asyncDuplicateSelections.value={};pendingJobAction.value=null;activeRows.value=[];activeRowStatus.value='error';activeRowPage.value=0;activeRowTotalPages.value=0;activeRowTotal.value=0
    uploadProgress.value={...uploadProgress.value,loaded:uploadFile.size,percent:100,stage:'排队'}
    showTaskCenter.value=true;await refreshImportJobs();toast(profile==='legacy-2026'?`已过滤 ${uploadProgress.value.removedMediaCount} 张图片，2026旧数据正在后台解析`:'新数据表格已上传，正在后台解析，不导入图片')
  }catch(error){if(error instanceof DOMException&&error.name==='AbortError')toast(profile==='legacy-2026'?'旧数据处理已取消':'上传已取消');else toast(error instanceof Error?error.message:'表格导入失败')}
  finally{asyncUploading.value=false;cancelActiveUpload=null;input.value=''}
}
function cancelUpload(){cancelActiveUpload?.()}
function formatBytes(value:number){if(value<1024)return `${value} B`;if(value<1024*1024)return `${(value/1024).toFixed(1)} KB`;return `${(value/1024/1024).toFixed(1)} MB`}
function rowMessage(row:PurchaseImportRowView){if(row.status==='history-skipped')return row.error||'该工作表的这一行已在历史批次处理，本次跳过，系统已有数据保持不变';if(row.action==='sku-backfill')return row.error||'补 SKU：关联到此前该行导入的原商品，不新增一份，保留图片和人工维护资料';const warnings=Array.isArray(row.payload.importWarnings)?row.payload.importWarnings.filter(item=>typeof item==='string') as string[]:[];return row.error||warnings.join('；')||'没有提醒'}
async function chooseImagePart(event:Event){const input=event.target as HTMLInputElement;const file=input.files?.[0];if(!file||!activeJob.value)return;imageUploading.value=true;try{activeJob.value=await uploadPurchaseImagePart(activeJob.value.id,imagePartNumber.value,file);imagePartNumber.value+=1;toast('图片分包上传成功')}catch(error){toast(error instanceof Error?error.message:'图片分包上传失败')}finally{imageUploading.value=false;input.value=''}}
async function executeJobAction(){if(!activeJob.value||!pendingJobAction.value)return;const id=activeJob.value.id;if(pendingJobAction.value==='confirm'&&!activeConfirmation.value.canConfirm){toast(activeContinuation.value?.blocked?'历史数据检查未通过，不能入库':!activeConfirmation.value.duplicatesResolved?'请先为每组重复SKU选择保留记录':'当前没有可确认入库的数据');return}try{if(pendingJobAction.value==='confirm')await confirmPurchaseImportJob(id,asyncDuplicateSelections.value);else if(pendingJobAction.value==='retry')await retryPurchaseImportJob(id);else if(pendingJobAction.value==='cancel')await cancelPurchaseImportJob(id);else await rollbackPurchaseImportJob(id);await refreshImportJobs(true);toast('任务操作已提交')}catch(error){await refreshImportJobs(true);toast(error instanceof Error?error.message:'任务操作失败')}finally{pendingJobAction.value=null}}

let toastTimer = 0
function toast(message: string) {
  notice.value = message
  window.clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => { notice.value = '' }, 3200)
}


function emptyRecord() {
  return normalizePurchaseRecord({ sourceRow: Date.now(), sku: '', skuOrigin: 'manual', catalogState: 'ready', stockStatus: '待确认', quotationDate: new Date().toISOString().slice(0, 10), importWarnings: [] })
}
type EntrySource = 'standard' | 'legacy_2026' | 'fob'
const entrySource = ref<EntrySource>('standard')
const entryMethod = ref<'manual' | 'excel'>('manual')
const fobEntryBusy = ref(false), fobEntryDirty = ref(false), confirmEditorClose = ref(false)
const newEntryDrafts = new Map<EntrySource, { record: PurchaseProductRecord; unitPrice: number | string | null; pricingDirty: boolean }>()
const entryBusy = computed(() => editorSaving.value || fobEntryBusy.value || asyncUploading.value)
function selectEntrySource(source: EntrySource) {
  if (!editor.value || editingOriginalSku.value || entryBusy.value || (source === 'fob' && !canMaintainFob.value)) return
  if (entrySource.value !== 'fob') newEntryDrafts.set(entrySource.value, { record: editor.value, unitPrice: legacyEditorUnitPrice.value, pricingDirty: legacyEditorPricingDirty.value })
  entrySource.value = source
  if (source === 'fob') return
  const saved = newEntryDrafts.get(source)
  editor.value = saved?.record ?? normalizePurchaseRecord({ ...emptyRecord(), dataSource: source, sourceSheet: '手工新增资料' })
  legacyEditorUnitPrice.value = saved?.unitPrice ?? null
  legacyEditorPricingDirty.value = saved?.pricingDirty ?? source === 'legacy_2026'
}
function closeEditor() {
  if (entryBusy.value) return
  if (!editingOriginalSku.value && (fobEntryDirty.value || editor.value?.sku || [...newEntryDrafts.values()].some(d => d.record.sku))) { confirmEditorClose.value = true; return }
  editor.value = null
}
function fobEntrySaved(counts: PasteSavedCounts) { editor.value = null; fobEntryDirty.value = false; fobPasteSaved(counts) }
async function importFromEditor(event: Event) {
  if (entryBusy.value || entrySource.value === 'fob') return
  const previousJob = activeJob.value?.id
  await chooseAsyncWorkbook(event, entrySource.value === 'legacy_2026' ? 'legacy-2026' : 'standard')
  if (activeJob.value?.id && activeJob.value.id !== previousJob) editor.value = null
}
function openEditor(record?: PurchaseProductRecord) {
  if (editorSaving.value) return
  editingOriginalSku.value = record?.sku || ''
  editor.value = record ? normalizePurchaseRecord(JSON.parse(JSON.stringify(record)) as PurchaseProductRecord) : emptyRecord()
  legacyEditorUnitPrice.value = legacyUntaxedUnitPrice(editor.value)
  legacyEditorPricingDirty.value = false
  entrySource.value = record?.dataSource === 'legacy_2026' ? 'legacy_2026' : 'standard'
  entryMethod.value = 'manual'; newEntryDrafts.clear(); fobEntryDirty.value = false; confirmEditorClose.value = false
  detail.value = null
}
const legacyEditorUnitPrice = ref<number | string | null>(null)
const legacyEditorPricingDirty = ref(false)
const legacyEditorIncludedPrice = computed(() => {
  if (!editor.value) return null
  return legacyEditorPricingDirty.value
    ? legacyAutoTaxPrice(legacyEditorUnitPrice.value, editor.value.taxPoint)
    : editor.value.taxIncludedPriceCny
})
function editorRecordForSave() {
  const record = editor.value!
  validateSpecialInvoice(record)
  return record.dataSource === 'legacy_2026' && legacyEditorPricingDirty.value
    ? withLegacyAutoTax(record, legacyEditorUnitPrice.value) : record
}
function requestCatalogState(record:PurchaseProductRecord,state:'ready'|'disabled'){detail.value=null;catalogAction.value={record,state}}
async function executeCatalogState(){
  if(!catalogAction.value||productActionBusy.value)return
  const {record,state}=catalogAction.value;productActionBusy.value=true
  try{await setPurchaseProductCatalogState(record.sku,state,record._version??-1);catalogAction.value=null;await reload();toast(state==='disabled'?`${record.sku} 已停用`:`${record.sku} 已重新启用`)}
  catch(error){toast(error instanceof Error?error.message:'采购资料状态修改失败')}
  finally{productActionBusy.value=false}
}
async function requestDelete(record:PurchaseProductRecord){
  detail.value=null;deleteTarget.value=record;deleteCheck.value=null;deleteConfirmation.value='';forceDelete.value=false;deleteError.value='';productActionBusy.value=true
  try{deleteCheck.value=await loadPurchaseDeletionCheck(record.sku)}catch(error){deleteTarget.value=null;toast(error instanceof Error?error.message:'删除检查失败')}
  finally{productActionBusy.value=false}
}
function closeDelete(force=false){if(productActionBusy.value&&!force)return;deleteTarget.value=null;deleteCheck.value=null;deleteConfirmation.value='';forceDelete.value=false;deleteError.value=''}
async function executeDelete(){
  if(!deleteTarget.value||!deleteCheck.value||(!deleteCheck.value.canDelete&&!(forceDelete.value&&canForceDelete.value))||!deleteConfirmationMatches.value||productActionBusy.value)return
  const target=deleteTarget.value;const forced=forceDelete.value&&canForceDelete.value;deleteError.value='';productActionBusy.value=true
  try{
    if(forced)await forceDeletePurchaseProduct(target.sku,deleteCheck.value.version,deleteConfirmation.value)
    else await deletePurchaseProduct(target.sku,deleteCheck.value.version)
    if(records.value.length===1&&currentPage.value>1)currentPage.value-=1
    closeDelete(true);await reload();toast(forced?`${target.sku} 已强制删除，历史报价和图片已保留`:`${target.sku} 已彻底删除`)
  }
  catch(error){deleteError.value=error instanceof Error?error.message:'采购资料删除失败';toast(deleteError.value)}
  finally{productActionBusy.value=false}
}
async function disableBlockedDelete(){if(!deleteTarget.value||deleteTarget.value.catalogState==='disabled')return;const target=deleteTarget.value;closeDelete();requestCatalogState(target,'disabled')}
async function saveEditor() {
  if (!editor.value||entryBusy.value||entrySource.value==='fob'||(!editingOriginalSku.value&&entryMethod.value==='excel')) return
  const sku = editor.value.sku.trim().toUpperCase().replace(/\s+/g, '')
  if (!sku) { toast('请填写 SKU'); return }
  if (records.value.some(item => item.dataSource !== 'fob' && item.sku === sku && item.sku !== editingOriginalSku.value)) { toast(`SKU ${sku} 已存在`); return }
  const wasGenerated = editor.value.skuOrigin === 'system'
  const pendingTemplate = editor.value.catalogState === 'pending_template' && Boolean(editingOriginalSku.value)
  if (pendingTemplate && sku !== editingOriginalSku.value) { toast('模板SKU转正式请使用“确认转正式”按钮'); return }
  let prepared: PurchaseProductRecord
  try { prepared = editorRecordForSave() }
  catch (error) { toast(error instanceof Error ? error.message : '采购价格无效'); return }
  const record = normalizePurchaseRecord({ ...prepared, sku, skuOrigin: wasGenerated && sku.startsWith('AUTO-') ? 'system' : 'manual' })
  const isNew=!editingOriginalSku.value
  const renamed=Boolean(editingOriginalSku.value&&editingOriginalSku.value!==sku)
  editorSaving.value=true
  try {
    const saved=editingOriginalSku.value
      ? await updatePurchaseProduct(editingOriginalSku.value,record)
      : (await upsertPurchaseProducts([record]))[0]
    editor.value = null
    if(saved&&!hasFilters.value&&currentPage.value===1&&!renamed){
      // The server response contains the authoritative version, readiness and costs.
      window.clearTimeout(searchTimer);invalidatePage();loading.value=false
      records.value=[saved,...records.value.filter(item=>item.dataSource==='fob'||item.sku!==saved.sku)].slice(0,pageSize.value)
      if(isNew)totalRecords.value++
      serverTotalPages.value=Math.ceil(totalRecords.value/pageSize.value)
      void refreshStats()
    }else await reload()
    toast(`${sku} 已保存${record.skuOrigin === 'system' ? '，请尽快修改系统生成 SKU' : ''}`)
  } catch (error) { toast(error instanceof Error ? error.message : '采购资料保存失败') }
  finally { editorSaving.value=false }
}

async function promoteEditor() {
  if (!editor.value || editorSaving.value || editor.value.catalogState !== 'pending_template' || !editingOriginalSku.value) return
  const legacy = editor.value.dataSource === 'legacy_2026'
  const targetSku = editor.value.sku.trim().toUpperCase().replace(/\s+/g, '')
  if (!targetSku || /^(TESTP|TEST|DEMO|MOCK)/i.test(targetSku) || targetSku.startsWith('AUTO-')) { toast('请先把SKU修改为非 TEST/DEMO/AUTO 的真实业务SKU'); return }
  editorSaving.value = true
  try {
    const pending = normalizePurchaseRecord({ ...editorRecordForSave(), sku: editingOriginalSku.value, catalogState: 'pending_template' })
    await upsertPurchaseProducts([pending])
    const refreshed = await loadPurchaseProduct(editingOriginalSku.value)
    await promotePurchaseProduct(editingOriginalSku.value, targetSku, refreshed._version ?? -1)
    editor.value = null
    await reload()
    toast(legacy ? `${targetSku} 已确认可参与报价` : `${targetSku} 已确认转为正式商品`)
  } catch (error) { toast(error instanceof Error ? error.message : '模板商品转正式失败') }
  finally { editorSaving.value = false }
}

function handleImage(event: Event, field: 'productImage' | 'physicalImage') {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file || !editor.value) return
  const reader = new FileReader()
  reader.onload = () => { if (editor.value) editor.value[field] = String(reader.result || '') }
  reader.readAsDataURL(file)
}
function showImage(src: string, title: string) { if (src) previewImage.value = { src, title } }
function value(value: unknown, suffix = '') { return value === '' || value == null ? '暂无数据' : `${value}${suffix}` }
function money(amount: number | null) { return amount == null ? '暂无数据' : `¥${amount.toFixed(2)}` }
function validUrl(link: string) { try { return Boolean(new URL(link)) } catch { return false } }
function unitFreight(record: PurchaseProductRecord, quantity: number) {
  const choice = purchaseFreightChoices(record).find(item => item.quantity === quantity)
  return choice ? `合计 ¥${choice.totalFreightCny.toFixed(2)} · 单件 ¥${choice.unitFreightCny.toFixed(2)}` : '暂无数据'
}
function dimensionSummary(record: PurchaseProductRecord) {
  if ([record.lengthCm, record.widthCm, record.heightCm].every(item => item == null)) return '暂无数据'
  return `${value(record.lengthCm)} × ${value(record.widthCm)} × ${value(record.heightCm)} cm`
}
function isLegacyImportJob(job: PurchaseImportJob) { return job.summary?.importProfile === 'legacy-2026' }
function jobSourceLabel(job: PurchaseImportJob) { return isLegacyImportJob(job) ? '2026旧数据' : '新数据' }
function freightDetailFields(record: PurchaseProductRecord) {
  return [['1件总运费(CNY)', money(record.singleFreightCny)], ['10件总运费(CNY)', money(record.freight10Cny)], ['100件总运费(CNY)', money(record.freight100Cny)]]
}

const detailFields = computed(() => detail.value ? [
  ['数据来源', purchaseSourceLabel(detail.value)], ['来源工作表', detail.value.sourceSheet], ['SKU*', detail.value.sku], ['类别', detail.value.category], ['产品图片（嵌入本格）', detail.value.productImage ? '已上传' : '暂无数据'], ['实物图（嵌入本格）', detail.value.physicalImage ? '已上传' : '暂无数据'],
  ['报价人*', detail.value.quotationOwner], ['报价日期*', detail.value.quotationDate], ['尺码', detail.value.size], ['颜色', detail.value.color], ['材质', detail.value.material],
  ['克重(g)*', value(detail.value.weightG, ' g')], ['长(cm)', value(detail.value.lengthCm, ' cm')], ['宽(cm)', value(detail.value.widthCm, ' cm')], ['高(cm)', value(detail.value.heightCm, ' cm')],
  ['起订量(件)*', value(detail.value.minOrderQty, ' 件')], [detail.value.dataSource==='legacy_2026' ? '未税采购单价(CNY/件)*' : '基准采购单价(CNY/件)*', money(detail.value.dataSource==='legacy_2026' ? legacyUntaxedUnitPrice(detail.value) : detail.value.purchasePriceCny)], ['阶梯价2起订量', value(detail.value.tier2MinQty, ' 件')], ['阶梯价2(CNY/件)', money(detail.value.tier2PriceCny)],
  ['阶梯价3起订量', value(detail.value.tier3MinQty, ' 件')], ['阶梯价3(CNY/件)', money(detail.value.tier3PriceCny)], ['阶梯价4起订量', value(detail.value.tier4MinQty, ' 件')], ['阶梯价4(CNY/件)', money(detail.value.tier4PriceCny)], ['阶梯价5起订量', value(detail.value.tier5MinQty, ' 件')], ['阶梯价5(CNY/件)', money(detail.value.tier5PriceCny)], ...freightDetailFields(detail.value),
  ['含专票价(CNY/件)', money(detail.value.specialTaxIncludedPriceCny)], ['专票点', detail.value.specialTaxPoint == null ? '暂无数据' : `${Number((detail.value.specialTaxPoint * 100).toFixed(6))}%`], ['专票类型', detail.value.specialInvoiceType],
  ['是否包邮', detail.value.freeShipping], ['含票价(CNY/件)', money(detail.value.taxIncludedPriceCny)], ['票点', detail.value.taxPoint == null ? '暂无数据' : `${(detail.value.taxPoint * 100).toFixed(2).replace(/\.00$/, '')}%`], ['票类型', detail.value.invoiceType],
  ['是否有货', detail.value.stockStatus], ['备注', detail.value.notes], ['工厂信息', detail.value.factoryInfo], ['货源链接1', detail.value.sourceLink1], ['货源链接2', detail.value.sourceLink2], ['货源链接3', detail.value.sourceLink3],
  ['相似货源', detail.value.similarSource], ['审核备注', detail.value.auditNotes],
] : [])
</script>

<template>
  <PurchasePasteDialog v-if="showUnifiedPasteDialog" unified @close="showUnifiedPasteDialog=false" @saved="pasteSaved" />
  <PurchasePasteDialog v-if="showPasteDialog" @close="showPasteDialog=false" @saved="pasteSaved" />
  <FobCatalogDetail v-if="fobDetail" :record="fobDetail" @close="fobDetail=null" />
  <FobPasteDialog v-if="canMaintainFob && showFobPasteDialog" :initial-sku="fobLookupSku" @close="showFobPasteDialog=false" @saved="fobPasteSaved" />
  <PurchaseHistoryDialog v-if="historySku" :sku="historySku" @close="historySku=''" />
  <section class="purchase-heading">
    <div><p>PURCHASE DATA CENTER</p><h1>采购资料维护</h1><span>按标准 Excel 模板批量导入并维护采购商品资料。</span></div>
    <div class="heading-actions">
      <a :href="TEMPLATE_URL" download>下载标准模板</a>
      <button class="outline" :class="{ active:showSupplierRecords }" @click="showSupplierRecords=true">供应商</button>
      <button class="new-import" @click="showUnifiedPasteDialog=true">统一粘贴资料（五档）</button>
      <button class="new-import" @click="showPasteDialog=true">粘贴新增</button>
      <button v-if="canMaintainFob" class="new-import" @click="openFob()">FOB 粘贴更新</button>
      <button class="new-import" :disabled="asyncUploading" @click="asyncFileInput?.click()">{{ asyncUploading && uploadProgress.profile==='standard' ? `${uploadProgress.percent}%` : '新数据导入' }}</button>
      <button class="legacy-import" :disabled="asyncUploading" @click="legacyFileInput?.click()">{{ asyncUploading && uploadProgress.profile==='legacy-2026' ? `${uploadProgress.percent}%` : '旧数据导入' }}</button>
      <button class="outline" @click="showTaskCenter=true">导入任务</button>
      <button class="primary" @click="openEditor()">＋ 新增采购资料</button>
      <input ref="asyncFileInput" hidden type="file" accept=".xlsx" @change="chooseAsyncWorkbook($event,'standard')">
      <input ref="legacyFileInput" hidden type="file" accept=".xlsx" @change="chooseAsyncWorkbook($event,'legacy-2026')">
    </div>
  </section>
  <SupplierRecordsPanel v-if="showSupplierRecords" @close="showSupplierRecords=false" @notice="toast" />
  <template v-else>
  <ShimoSyncPanel />
  <PurchaseRankingsPanel />
  <p class="append-import-help"><b>新数据导入</b> 使用当前标准模板，入库后统一标记“新数据”。无 SKU 的行也可先入库，以后在原行补 SKU，会补到原商品并保留图片和人工维护资料。保持文件名、工作表名和旧行位置不变，新数据放在末尾；旧行除补空白 SKU 外的内容变化会拦截。</p>
  <p class="legacy-import-help"><b>旧数据导入</b> 用于以前未标准化的采购表，系统会先在本机过滤 Excel 图片；入库后统一标记“2026旧数据”。无克重、有效价格或1件运费的商品仅可补全资料，不能参与报价。</p>
  <section v-if="asyncUploading" class="upload-status"><div><b>{{ uploadProgress.fileName }} <em :class="{legacy:uploadProgress.profile==='legacy-2026'}">{{ uploadProgress.profile==='legacy-2026' ? '2026旧数据' : '新数据' }}</em></b><span v-if="uploadProgress.removedMediaCount">原始 {{ formatBytes(uploadProgress.originalSize) }} → 无图数据 {{ formatBytes(uploadProgress.size) }} · 已过滤 {{ uploadProgress.removedMediaCount }} 张图片 · 减少 {{ uploadProgress.reductionPercent }}%</span><span v-else>{{ formatBytes(uploadProgress.loaded) }} / {{ formatBytes(uploadProgress.size) }}<template v-if="uploadProgress.bytesPerSecond"> · {{ formatBytes(uploadProgress.bytesPerSecond) }}/s</template></span></div><strong>{{ uploadProgress.stage }} {{ uploadProgress.percent }}%</strong><div class="progress"><i :style="{width:`${uploadProgress.percent}%`}"></i></div><button @click="cancelUpload">取消</button></section>

  <PurchaseSalesPanel :refresh-key="salesRefreshKey" @edit="editSalesSku" />
  <section class="stats" style="grid-template-columns:repeat(3,minmax(0,1fr))">
    <article><small>普通采购资料</small><b>{{ purchaseStats.total }}</b><span>新数据 / 2026旧数据</span></article>
    <article><small>普通采购可报价</small><b>{{ readyCount }}</b><span>关键成本资料完整</span></article>
    <article><small>普通采购待补充</small><b class="orange">{{ pendingCount }}</b><span>空值显示“暂无数据”</span></article>
  </section>

  <section class="toolbar">
    <label>⌕ <input v-model="search" aria-label="搜索普通采购与FOB资料" placeholder="搜索 SKU、类别、报价人、尺码、颜色或工厂"></label>
    <div class="date-filter" role="group" aria-label="报价日期范围">
      <b>报价日期</b>
      <DateRangePicker :from="dateFrom" :to="dateTo" @change="range => { dateFrom=range.from; dateTo=range.to }" />
      <a v-if="!loading && !dateRangeError && totalRecords" class="sku-download" :href="exportUrl" :title="`下载全部筛选结果，共 ${totalRecords} 条`" download>下载筛选 SKU</a>
      <button v-else class="sku-download" disabled>下载筛选 SKU</button>
    </div>
    <button @click="resetFilters">重置筛选</button>
    <span>普通采购与FOB · 共 {{ totalRecords }} 条 · 当前页 {{ tieredCount }} 条含阶梯价<span v-if="totalRecords"> · 当前 {{ pageStart + 1 }}–{{ pageEnd }} 条</span></span>
  </section>
  <p v-if="dateRangeError" class="filter-message error" role="alert">{{ dateRangeError }}</p>
  <p v-else-if="dateFrom || dateTo" class="filter-message">按采购资料中的报价日期筛选，包含起止当天；无有效报价日期的资料不计入。下载全部筛选结果，不限当前页。</p>

  <section class="table-card">
    <div v-if="loading" class="empty">正在读取采购数据…</div>
    <div v-else-if="!filtered.length" class="empty"><b>{{ hasFilters ? '没有符合筛选条件的采购资料' : '暂无采购数据' }}</b><span>{{ hasFilters ? '请调整报价日期范围或搜索条件。' : '当前模板请选择“新数据导入”，历史采购表请选择“旧数据导入”。' }}</span></div>
    <table v-else>
      <colgroup><col class="col-product"><col class="col-price"><col class="col-weight"><col class="col-freight"><col class="col-description"><col class="col-status"><col class="col-actions"></colgroup>
      <thead><tr><th>类别 / SKU</th><th>采购阶梯价格</th><th>重量与尺寸</th><th>国内运费</th><th>尺码 / 颜色</th><th>资料状态</th><th>操作</th></tr></thead>
      <tbody><template v-for="record in pagedRecords" :key="`${record.dataSource}:${record.sku}`">
      <FobCatalogRow v-if="record.dataSource==='fob'" :record="record" :can-maintain="canMaintainFob" @detail="fobDetail=record" @maintain="openFob(record.sku)" />
      <tr v-else :data-sku="record.sku" :data-source="record.dataSource">
        <td><div class="product"><button v-if="record.productImage" @click="showImage(record.productImage,`${record.sku} 产品图片`)"><img :src="record.productImage" :alt="record.sku"></button><PurchaseCategoryBadge v-else :category="record.category" /><span><b>{{ record.category || '暂无数据' }}</b><small class="product-sku">{{ record.sku }}</small><em class="source-badge" :class="{legacy:record.dataSource==='legacy_2026'}">{{ purchaseSourceLabel(record) }}</em><em v-if="record.skuOrigin==='system'">系统生成，请修改</em><small>报价人：{{ record.quotationOwner || '暂无数据' }}</small><small>报价日期：{{ record.quotationDate || '暂无数据' }}</small></span></div></td>
        <td><LegacyPurchasePrices v-if="record.dataSource==='legacy_2026'" :record="record" /><div v-else-if="record.priceTiers.length" class="purchase-tiers"><span v-for="(tier,index) in record.priceTiers" :key="`${tier.minQty}-${tier.maxQty}`" :class="{ base:index===0 }"><small>第{{ index+1 }}档 · {{ tier.maxQty == null ? `${tier.minQty}件起` : `${tier.minQty}–${tier.maxQty}件` }}</small><b>¥{{ tier.unitPriceCny.toFixed(2) }}/件</b></span></div><span v-else class="no-data">暂无采购价格</span></td>
        <td class="weight-cell"><b>{{ value(record.weightG,' g') }}</b><small>{{ dimensionSummary(record) }}</small><small>起订 {{ value(record.minOrderQty,' 件') }}</small></td>
        <td class="freight-cell"><template v-if="purchaseFreightChoices(record).length"><small v-for="choice in purchaseFreightChoices(record)" :key="choice.quantity">{{ choice.quantity }}件 {{ unitFreight(record,choice.quantity) }}</small></template><small v-else>暂无数据</small></td>
        <td class="description-cell"><b>{{ record.size || '暂无数据' }}</b><small>{{ record.color || '暂无数据' }}</small><small>实物图：{{ record.physicalImage ? '已上传' : '暂无数据' }}</small></td>
        <td><em :class="{ ready:record.quoteReady, warn:!record.quoteReady }">{{ record.status }}</em><small>库存：{{ record.stockStatus || '暂无数据' }}</small><small v-if="!record.quoteReady" class="quote-blocked">{{ purchaseQuoteBlockingMessage(record) }}</small></td>
        <td class="actions"><button @click="detail=record">查看详情</button><button @click="openEditor(record)">编辑</button><button @click="historySku=record.sku">修改记录</button><button v-if="record.catalogState!=='disabled'" @click="requestCatalogState(record,'disabled')">停用</button><button v-else @click="requestCatalogState(record,'ready')">启用</button><button class="danger-link" @click="requestDelete(record)">删除</button></td>
      </tr></template></tbody>
    </table>
    <footer v-if="totalRecords" class="pagination" aria-label="采购资料分页">
      <span>第 {{ currentPage }} / {{ totalPages }} 页</span>
      <nav>
        <button :disabled="currentPage===1" @click="goToPage(currentPage-1)">上一页</button>
        <template v-for="page in visiblePages" :key="page">
          <i v-if="typeof page !== 'number'">…</i>
          <button v-else :class="{ active:page===currentPage }" :aria-current="page===currentPage ? 'page' : undefined" @click="goToPage(page)">{{ page }}</button>
        </template>
        <button :disabled="currentPage===totalPages" @click="goToPage(currentPage+1)">下一页</button>
      </nav>
      <label>每页<select v-model.number="pageSize"><option :value="10">10 条</option><option :value="20">20 条</option><option :value="50">50 条</option></select></label>
    </footer>
  </section>

  <div v-if="showTaskCenter" class="mask" @click.self="showTaskCenter=false"><section class="modal task-center-modal">
    <button class="close" @click="showTaskCenter=false">×</button><small>EXCEL IMPORT TASKS</small><h2>采购 Excel 导入任务</h2><p>按同名文件、工作表名和 Excel 实际行号接着导入。无 SKU 的行先入库；以后原行只补 SKU 时更新原商品，不重复新增。其余旧内容保持不变，新数据放在末尾。</p>
    <div class="task-center-grid">
      <aside class="job-list">
        <div class="job-list-tabs"><button :class="{selected:!archivedJobs}" :disabled="taskMaintenanceBusy" @click="changeJobList(false)">当前任务</button><button :class="{selected:archivedJobs}" :disabled="taskMaintenanceBusy" @click="changeJobList(true)">已归档</button></div>
        <div class="job-list-meta"><span>共 {{ jobTotal }} 条</span><button :disabled="jobListLoading||taskMaintenanceBusy" @click="refreshImportJobs()">刷新</button></div>
        <div class="job-list-items">
        <div v-for="job in importJobs" :key="job.id" class="job-list-item" :class="{active:activeJob?.id===job.id}">
          <button class="job-select" :disabled="taskMaintenanceBusy" @click="selectImportJob(job)"><b>{{ job.sourceName }} <em :class="{legacy:isLegacyImportJob(job)}">{{ jobSourceLabel(job) }}</em></b><span>{{ jobPhaseLabel[job.phase] || jobStatusLabel[job.status] || job.status }} · {{ job.progressPercent }}%</span><small>{{ new Date(job.createdAt).toLocaleString() }}</small></button>
          <button v-if="archivedJobs" class="job-maintenance" :disabled="taskMaintenanceBusy" :aria-label="`恢复任务 ${job.sourceName}`" @click="restoreTask(job)">恢复任务</button>
          <button v-else class="job-maintenance" :disabled="taskMaintenanceBusy||!['ready','failed','cancelled','completed','completed-with-errors','rolled-back'].includes(job.status)" :title="['ready','failed','cancelled','completed','completed-with-errors','rolled-back'].includes(job.status)?'检查后删除未入库任务或归档历史任务':'任务执行或排队中，暂不能整理'" :aria-label="`删除任务 ${job.sourceName}`" @click="requestTaskRemoval(job)">删除任务</button>
        </div>
        <p v-if="!importJobs.length">{{ jobListLoading?'正在读取任务…':archivedJobs?'暂无归档任务':'暂无导入任务' }}</p>
        </div>
        <nav class="job-pagination" aria-label="导入任务分页"><button :disabled="jobPage===0||jobListLoading||taskMaintenanceBusy" @click="changeJobList(archivedJobs,jobPage-1)">上一页</button><span>{{ jobPage+1 }} / {{ Math.max(1,jobTotalPages) }}</span><button :disabled="jobPage+1>=jobTotalPages||jobListLoading||taskMaintenanceBusy" @click="changeJobList(archivedJobs,jobPage+1)">下一页</button></nav>
      </aside>
      <main v-if="activeJob" class="job-detail">
        <header><div><b>{{ activeJob.sourceName }} <em class="task-source-badge" :class="{legacy:isLegacyImportJob(activeJob)}">{{ jobSourceLabel(activeJob) }}</em></b><span :class="['job-status',activeJob.status]">{{ jobStatusLabel[activeJob.status] || activeJob.status }}</span></div><strong>{{ activeJob.progressPercent }}%</strong></header>
        <div class="progress"><i :style="{ width:`${activeJob.progressPercent}%` }"></i></div>
        <div class="job-stats" :class="{'with-sku-backfill':activeContinuation}"><span><b>{{ activeJob.totalRows }}</b>总行数</span><span><b>{{ activeJob.validRows }}</b>合格</span><span><b>{{ activeJob.errorRows }}</b>错误</span><span><b>{{ activeJob.addedRows }}</b>新增商品</span><span v-if="activeContinuation"><b>{{ activeConfirmation.skuBackfillCount }}</b>计划补 SKU</span><span><b>{{ activeJob.updatedRows }}</b>{{ activeContinuation ? '覆盖资料' : '覆盖' }}</span><span><b>{{ activeJob.conflictRows }}</b>冲突</span></div>
        <section v-if="activeContinuation && (activeContinuation.sheets.length || activeContinuation.blocked)" class="continuation-summary" :class="{blocked:activeContinuation.blocked}">
          <header><b>固定表格续传</b><span>{{ activeContinuation.baselineFound ? '已匹配历史记录' : '首次记录此表格' }}</span></header>
          <p>历史已处理、本次跳过 <b>{{ activeContinuation.skippedRows }}</b> 行 · 本次待处理 <b>{{ activeContinuation.pendingRows }}</b> 行（含错误、冲突）</p>
          <p v-if="activeConfirmation.skuBackfillCount">计划为 <b>{{ activeConfirmation.skuBackfillCount }}</b> 行的原商品补 SKU，保留其图片和人工维护资料，不新增重复商品。此处为校验计划数，成功情况请查看任务状态及冲突行。</p>
          <p v-if="!activeContinuation.baselineFound">未找到相同文件名的历史记录，本次按新来源校验。请先确认文件名，避免无 SKU 的旧数据重复新增。</p>
          <p v-if="activeContinuation.blocked" class="continuation-blocked" role="alert"><b>续传已停止：</b>{{ activeContinuation.reason || '历史数据检查未通过，请检查文件名、工作表名和旧行是否改变。' }} 请按提示修正表格后重新上传，本次不会入库。</p>
          <p v-else-if="activeContinuation.pendingRows===0" class="continuation-empty">本次没有需要入库的数据，历史已处理行均已跳过，系统已有商品不变。</p>
          <p v-else-if="activeJob.status==='ready'">确认后仅处理本次可入库行；错误行需修正后补导。历史未变化的行会跳过，补 SKU 只关联原商品；目标 SKU 被占用或原商品已有不同正式 SKU 时会阻止入库。</p>
          <div v-if="activeContinuation.sheets.length" class="continuation-sheets"><article v-for="sheet in activeContinuation.sheets" :key="sheet.sheetName">
            <b>{{ sheet.sheetName }}</b>
            <span>历史已处理最末行：{{ sheet.lastImportedRow > (activeJob.summary?.sheetSummaries?.find(item=>item.sheetName===sheet.sheetName)?.headerRow ?? 1) ? `第 ${sheet.lastImportedRow} 行` : '尚无成功数据记录' }}</span>
            <span>{{ sheet.newRows+sheet.retryRows+(sheet.skuBackfillRows || 0)>0 ? (['completed','completed-with-errors','rolled-back'].includes(activeJob.status) ? '本次处理起始行' : '本次待处理起始行') : '下次追加起始行' }}：第 {{ sheet.nextRow }} 行</span>
            <small>跳过 {{ sheet.skippedRows }} 行 · 追加 {{ sheet.newRows }} 行 · 旧行补导 {{ sheet.retryRows }} 行 · 计划补 SKU {{ sheet.skuBackfillRows || 0 }} 行</small>
          </article></div>
          <small>各工作表分别记录；行号包含表头和空行。补 SKU 或旧行补导的起点可能早于历史最末行。</small>
        </section>
        <p v-if="activeJob.summary?.importMode==='text-only'" class="parse-summary"><template v-if="isLegacyImportJob(activeJob)">2026旧数据 · 原始 {{ formatBytes(activeJob.summary.originalSizeBytes || activeJob.summary.sourceBytes || 0) }} · 无图上传 {{ formatBytes(activeJob.summary.uploadedBytes || activeJob.summary.sourceBytes || 0) }} · 已过滤 {{ activeJob.summary.removedMediaCount || 0 }} 张图片</template><template v-else>新数据 · 仅导入表格数据 · 已上传 {{ formatBytes(activeJob.summary.uploadedBytes || activeJob.summary.sourceBytes || 0) }} · 不导入 Excel 图片</template></p>
        <p v-if="activeJob.summary?.textParseMillis!=null" class="parse-summary">文本解析 {{ activeJob.summary.textParseMillis }} ms · 临时 SKU {{ activeJob.summary.generatedSkuRows || 0 }} 条 · 提醒 {{ activeJob.summary.warningCount || 0 }} 条</p>
        <div v-if="activeJob.summary?.sheetSummaries?.length" class="sheet-summaries"><article v-for="sheet in activeJob.summary.sheetSummaries" :key="sheet.sheetName" :class="{skipped:!sheet.recognized}"><b>{{ sheet.sheetName }}</b><span>{{ sheet.recognized ? `识别成功，${sheet.dataRows} 条数据` : '未发现 SKU 表头，已跳过' }}</span><small v-if="sheet.recognized">表头第 {{ sheet.headerRow }} 行 · 未知列 {{ sheet.unknownColumns.length }} · 缺少字段 {{ sheet.missingColumns.length }} · 忽略空行 {{ sheet.ignoredRows }}</small><small v-if="sheet.unknownColumns.length">未知列：{{ sheet.unknownColumns.join('、') }}</small></article></div>
        <p v-if="activeJob.error" class="job-error">{{ activeJob.error }}</p>
        <div v-if="!isLegacyImportJob(activeJob)&&!activeJob.archivedAt&&['queued','parsing','ready','failed'].includes(activeJob.status)" class="image-part-upload"><label>图片ZIP分包编号 <input v-model.number="imagePartNumber" type="number" min="1"></label><button :disabled="imageUploading" @click="imagePartInput?.click()">{{ imageUploading?'上传中…':'上传图片分包' }}</button><small>命名：SKU-product.jpg / SKU-physical.jpg；已上传 {{ activeJob.imageParts }} 包</small><input ref="imagePartInput" hidden type="file" accept=".zip" @change="chooseImagePart"></div>
        <div v-if="activeJob.imagePartDetails?.length" class="image-part-list"><button v-for="part in activeJob.imagePartDetails" :key="part.partNumber" :class="part.status" :title="part.error || part.fileName" @click="part.status==='failed' && (imagePartNumber=part.partNumber)"><b>分包 {{ part.partNumber }}</b><span>{{ part.status==='completed'?'已完成':part.status==='failed'?'失败，点击选择替换':'待处理' }}</span><small v-if="part.error">{{ part.error }}</small></button></div>
        <div class="row-filter"><button :class="{active:activeRowStatus===''}" @click="activeRowStatus='';refreshJobRows()">全部行</button><button :class="{active:activeRowStatus==='valid'}" @click="activeRowStatus='valid';refreshJobRows()">合格/提醒</button><button :class="{active:activeRowStatus==='error'}" @click="activeRowStatus='error';refreshJobRows()">错误行</button><button :class="{active:activeRowStatus==='conflict'}" @click="activeRowStatus='conflict';refreshJobRows()">冲突行</button><button v-if="activeContinuation" :class="{active:activeRowStatus==='history-skipped'}" @click="activeRowStatus='history-skipped';refreshJobRows()">历史已跳过</button><a :href="purchaseImportErrorsUrl(activeJob.id)" download>下载错误清单</a></div>
        <div class="job-rows"><p v-if="!activeRows.length">当前没有对应记录</p><article v-for="row in activeRows" :key="`${row.sourceSheet}-${row.sourceRow}`"><b>{{ row.sourceSheet }} · 第 {{ row.sourceRow }} 行 · {{ row.sku }}</b><span>{{ rowMessage(row) }}</span></article></div>
        <div v-if="activeRowTotal" class="job-row-pages"><span>共 {{ activeRowTotal }} 行 · 第 {{ activeRowPage+1 }} / {{ activeRowTotalPages }} 页</span><button :disabled="activeRowPage===0" @click="refreshJobRows(activeRowPage-1)">上一页</button><button :disabled="activeRowPage+1>=activeRowTotalPages" @click="refreshJobRows(activeRowPage+1)">下一页</button></div>
        <p v-if="activeJob.archivedAt" class="archived-task-note">此任务已归档。商品与续传记录保留；恢复后才可继续操作。</p><div v-else-if="pendingJobAction" class="action-confirm"><div v-if="pendingJobAction==='confirm'&&activeDuplicateGroups.length" class="async-duplicate-groups"><b>重复 SKU：每组选择一条后才能入库</b><fieldset v-for="group in activeDuplicateGroups" :key="group.sku"><legend>{{ group.sku }}</legend><label v-for="choice in group.choices" :key="`${choice.sourceSheet}-${choice.sourceRow}`"><input v-model="asyncDuplicateSelections[group.sku]" type="radio" :value="choice">{{ choice.sourceSheet }} · 第 {{ choice.sourceRow }} 行</label></fieldset></div><p v-if="pendingJobAction==='confirm'&&activeContinuation" class="confirm-counts">新增商品 {{ activeJob.addedRows }} 条 · 补 SKU {{ activeConfirmation.skuBackfillCount }} 条<template v-if="activeJob.updatedRows"> · 覆盖已有商品资料 {{ activeJob.updatedRows }} 条</template><template v-if="activeDuplicateGroups.length"> · 另有 {{ activeDuplicateGroups.length }} 组重复 SKU 按选择入库</template></p><span>确认执行“{{ pendingJobAction==='confirm'?`批次入库 ${activeConfirmation.count} 条`:pendingJobAction==='rollback'?'整批回滚':pendingJobAction==='retry'?'重试任务':'取消任务' }}”吗？</span><button @click="pendingJobAction=null">返回</button><button class="primary" :disabled="pendingJobAction==='confirm'&&!activeConfirmation.canConfirm" @click="executeJobAction">确认执行</button></div>
        <footer v-else><button v-if="['queued','parsing','ready'].includes(activeJob.status)" @click="pendingJobAction='cancel'">取消任务</button><button v-if="activeJob.status==='failed'" @click="pendingJobAction='retry'">重试</button><button v-if="['completed','completed-with-errors'].includes(activeJob.status)" @click="pendingJobAction='rollback'">整批回滚</button><button v-if="activeConfirmation.canReview" class="primary" @click="pendingJobAction='confirm'">确认入库 {{ activeConfirmation.count }} 条</button></footer>
      </main>
      <main v-else class="job-detail empty">{{ taskDetailLoading ? '正在读取导入任务…' : '请选择一个导入任务' }}</main>
    </div>
  </section></div>

  <div v-if="detail" class="mask" @click.self="detail=null"><section class="modal detail-modal">
    <button class="close" @click="detail=null">×</button><small>PURCHASE SOURCE DETAIL</small><h2>采购资料详情</h2><p>票点与票类型独立保存，空字段统一显示“暂无数据”</p>
    <div class="detail-images"><button v-if="detail.productImage" @click="showImage(detail.productImage,`${detail.sku} 产品图片`)"><img :src="detail.productImage"><span>产品图片</span></button><button v-if="detail.physicalImage" @click="showImage(detail.physicalImage,`${detail.sku} 实物图`)"><img :src="detail.physicalImage"><span>实物图</span></button><i v-if="!detail.productImage && !detail.physicalImage">暂无图片</i></div>
    <div class="detail-grid"><div v-for="field in detailFields" :key="field[0]" :class="{ wide:['备注','工厂信息','审核备注'].includes(String(field[0])) }"><small>{{ field[0] }}</small><a v-if="String(field[0]).includes('货源') && validUrl(String(field[1]))" :href="String(field[1])" target="_blank" rel="noopener">打开链接</a><p v-else>{{ field[1] || '暂无数据' }}</p></div></div>
    <footer><button @click="detail=null">关闭</button><button class="danger-link" @click="requestDelete(detail)">删除</button><button v-if="detail.catalogState!=='disabled'" @click="requestCatalogState(detail,'disabled')">停用</button><button v-else @click="requestCatalogState(detail,'ready')">启用</button><button class="primary" @click="openEditor(detail)">编辑资料</button></footer>
  </section></div>

  <div v-if="catalogAction" class="mask" @click.self="!productActionBusy && (catalogAction=null)"><section class="modal product-action-modal">
    <button class="close" :disabled="productActionBusy" @click="catalogAction=null">×</button><small>PURCHASE CATALOG STATE</small><h2>{{ catalogAction.state==='disabled'?'停用采购资料':'重新启用采购资料' }}</h2>
    <p><b>{{ catalogAction.record.sku }}</b></p><div class="action-warning">{{ catalogAction.state==='disabled'?'停用后保留历史资料和图片，但不能参与新报价。':'启用后将重新按资料完整度决定是否可参与报价。' }}</div>
    <footer><button :disabled="productActionBusy" @click="catalogAction=null">取消</button><button class="primary" :disabled="productActionBusy" @click="executeCatalogState">{{ productActionBusy?'处理中…':catalogAction.state==='disabled'?'确认停用':'确认启用' }}</button></footer>
  </section></div>

    <div v-if="removalTarget" class="mask task-removal-mask"><section class="modal product-action-modal" role="dialog" aria-modal="true" aria-labelledby="task-removal-title">
    <small>IMPORT TASK MAINTENANCE</small><h2 id="task-removal-title">{{ removalTarget.check.action==='archive'?'归档导入任务':removalTarget.check.action==='delete'?'彻底删除未入库任务':'暂不能删除任务' }}</h2>
    <p class="task-source-name">{{ removalTarget.job.sourceName }}</p><div class="action-warning" :class="{danger:removalTarget.check.action==='delete'}">{{ removalTarget.check.reason }}</div>
    <p>此操作不会删除采购商品、报价记录或现有图片。归档不等于整批回滚。</p>
    <footer><button :disabled="taskMaintenanceBusy" @click="removalTarget=null">返回</button><button v-if="removalTarget.check.action!=='blocked'" :disabled="taskMaintenanceBusy" :class="removalTarget.check.action==='delete'?'danger-button':'primary'" @click="removeTask()">{{ taskMaintenanceBusy?'处理中…':removalTarget.check.action==='archive'?'确认归档':'确认彻底删除' }}</button></footer>
  </section></div>
  <div v-if="deleteTarget" class="mask" @click.self="closeDelete()"><section class="modal product-action-modal" role="dialog" aria-modal="true" aria-labelledby="purchase-delete-title">
    <button class="close" :disabled="productActionBusy" @click="closeDelete()">×</button><small>PURCHASE SAFE DELETE</small><h2 id="purchase-delete-title">{{ forceDelete ? '强制删除采购资料' : '删除采购资料' }}</h2><p><b>{{ deleteTarget.sku }}</b></p>
    <div v-if="!deleteCheck" class="delete-loading">正在检查报价、草稿、模板和导入批次引用…</div>
    <template v-else-if="!deleteCheck.canDelete">
      <div class="action-warning danger">该商品存在业务引用，普通删除不可用。{{ canForceDelete ? '超级管理员可选择强制删除并保留历史记录。' : '可停用该商品；如需强制删除，请联系超级管理员。' }}</div>
      <div class="reference-grid"><span><b>{{ deleteCheck.quotationRecords }}</b>报价记录</span><span><b>{{ deleteCheck.drafts }}</b>报价草稿</span><span><b>{{ deleteCheck.templates }}</b>报价模板</span><span><b>{{ deleteCheck.importBatches }}</b>未回滚导入批次</span><span><b>{{ deleteCheck.imageCount }}</b>图片关系</span></div>
      <p v-if="deleteCheck.importBatches" class="rollback-hint">该商品关联导入批次。强制删除后，相关批次的整批回滚会报告商品已删除的冲突；导入记录仍保留。正在导入或回滚时暂不能删除。</p>
      <label v-if="canForceDelete" class="force-delete-option"><input v-model="forceDelete" type="checkbox" :disabled="productActionBusy" @change="deleteConfirmation='';deleteError=''">强制删除，保留历史报价</label>
      <template v-if="forceDelete && canForceDelete">
        <p>仅移除当前采购资料，历史报价的商品快照、图片、金额和审核状态保持不变。草稿、模板保留，但再次报价需重新选择有效 SKU。删除不能通过页面撤销，操作及原采购资料将留存审计。</p>
        <label class="delete-confirmation">请输入完整 SKU <b>{{ deleteTarget.sku }}</b> 以确认<input v-model="deleteConfirmation" :disabled="productActionBusy" autocomplete="off" :placeholder="deleteTarget.sku"></label>
      </template>
    </template>
    <template v-else>
      <div class="action-warning danger">此操作不可恢复，将删除商品及 {{ deleteCheck.imageCount }} 个图片关系；无其他引用的图片会进入清理队列。</div>
      <label class="delete-confirmation">请输入完整 SKU <b>{{ deleteTarget.sku }}</b> 以确认<input v-model="deleteConfirmation" autocomplete="off" :placeholder="deleteTarget.sku"></label>
    </template>
    <p v-if="deleteError" class="action-warning danger" role="alert">{{ deleteError }}</p>
    <footer><button :disabled="productActionBusy" @click="closeDelete()">取消</button><button v-if="deleteCheck&&!deleteCheck.canDelete&&!forceDelete&&deleteTarget.catalogState!=='disabled'" :disabled="productActionBusy" @click="disableBlockedDelete">停用该商品</button><button v-if="deleteCheck?.canDelete || (deleteCheck && forceDelete && canForceDelete)" class="danger-button" :disabled="productActionBusy||!deleteConfirmationMatches" @click="executeDelete">{{ productActionBusy?'删除中…':forceDelete?'确认强制删除':'确认彻底删除' }}</button></footer>
  </section></div>

  <div v-if="editor" class="mask"><section class="modal editor-modal">
    <button :disabled="entryBusy" class="close" aria-label="关闭采购资料编辑" @click="closeEditor">×</button><small>PURCHASE DATA EDITOR</small><h2>{{ editingOriginalSku ? '编辑采购资料' : '新增采购资料' }}</h2><p>{{ editingOriginalSku ? '保留原资料类型；空字段保存后显示“暂无数据”。' : '选择资料类型，再手工填写或从 Excel 导入。' }}</p>
    <template v-if="!editingOriginalSku">
      <div class="entry-source-options" role="group" aria-label="资料类型">
        <button :disabled="entryBusy" :aria-pressed="entrySource==='standard'" @click="selectEntrySource('standard')">新数据<small>标准采购资料</small></button>
        <button :disabled="entryBusy" :aria-pressed="entrySource==='legacy_2026'" @click="selectEntrySource('legacy_2026')">2026旧数据<small>历史采购资料</small></button>
        <button v-if="canMaintainFob" :disabled="entryBusy" :aria-pressed="entrySource==='fob'" @click="selectEntrySource('fob')">FOB数据<small>FOB 报价专用资料</small></button>
      </div>
      <p class="entry-source-help">{{ entrySource==='fob' ? '保存到 FOB 资料库，同 SKU 的普通采购资料保留。' : entrySource==='legacy_2026' ? '保存为2026旧数据，未税采购价和票点按旧数据规则计算。' : '保存为新数据，使用标准采购资料。' }}</p>
      <div v-if="entrySource!=='fob'" class="entry-methods"><button :disabled="entryBusy" :aria-pressed="entryMethod==='manual'" @click="entryMethod='manual'">手工填写</button><button :disabled="entryBusy" :aria-pressed="entryMethod==='excel'" @click="entryMethod='excel'">Excel 文件导入</button></div>
    </template>
    <p v-else class="entry-source-help">资料类型：{{ purchaseSourceLabel(editor) }}</p>
    <FobPurchaseEntry v-if="!editingOriginalSku && canMaintainFob" v-show="entrySource==='fob'" :active="entrySource==='fob'" @busy="fobEntryBusy=$event" @dirty="fobEntryDirty=$event" @saved="fobEntrySaved" />
    <section v-if="!editingOriginalSku && entrySource!=='fob' && entryMethod==='excel'" class="entry-file-panel"><h3>导入{{ entrySource==='legacy_2026' ? '2026旧数据' : '新数据' }}采购表</h3><p>上传后进入现有导入任务中心，核对解析结果再确认入库。</p><input type="file" accept=".xlsx" aria-label="选择普通采购Excel文件" :disabled="entryBusy" @change="importFromEditor"><p>仅导入文字资料，表格中的图片不导入。{{ asyncUploading ? uploadProgress.stage+' '+uploadProgress.percent+'%' : '' }}</p></section>
    <div v-if="editor.skuOrigin==='system'" class="generated-warning">系统生成 SKU 必须修改成真实 SKU 后，才可以参与报价。</div>
    <div v-else-if="editor.catalogState==='pending_template'" class="generated-warning">{{ editor.dataSource==='legacy_2026' ? '请补全克重、有效价格和旧数据单档运费，再点击“确认可参与报价”。类别、尺寸和图片为空不阻断报价。' : '当前是模板待补全目录。保存不会解除锁定；改成真实业务SKU并点击“确认转正式”后才可参与报价。' }}</div>
    <fieldset v-show="entrySource!=='fob' && (editingOriginalSku || entryMethod==='manual')" class="form-grid" :disabled="entryBusy">
      <label>1. SKU*<input v-model="editor.sku" :class="{ alert:editor.skuOrigin==='system' }"></label><label>2. 类别*<input v-model="editor.category"></label>
      <label class="wide">3. 产品图片（嵌入本格）<div class="upload"><img v-if="editor.productImage" :src="editor.productImage"><input type="file" accept="image/*" @change="handleImage($event,'productImage')"><button v-if="editor.productImage" @click.prevent="editor.productImage=''">移除</button></div></label>
      <label class="wide">4. 实物图（嵌入本格）<div class="upload"><img v-if="editor.physicalImage" :src="editor.physicalImage"><input type="file" accept="image/*" @change="handleImage($event,'physicalImage')"><button v-if="editor.physicalImage" @click.prevent="editor.physicalImage=''">移除</button></div></label>
      <label>5. 报价人*<input v-model="editor.quotationOwner"></label><label>6. 报价日期*<input v-model="editor.quotationDate" type="date"></label>
      <label>7. 尺码<input v-model="editor.size"></label><label>8. 颜色<input v-model="editor.color"></label><label>9. 材质<input v-model="editor.material"></label>
      <label>9. 克重(g)*<input v-model.number="editor.weightG" type="number" min="0" step="0.01"></label><label>10. 长(cm)<input v-model.number="editor.lengthCm" type="number" min="0" step="0.01"></label>
      <label>11. 宽(cm)<input v-model.number="editor.widthCm" type="number" min="0" step="0.01"></label><label>12. 高(cm)<input v-model.number="editor.heightCm" type="number" min="0" step="0.01"></label>
      <label>13. 起订量(件)*<input v-model.number="editor.minOrderQty" type="number" min="1" step="1"></label>
      <label v-if="editor.dataSource==='legacy_2026'">14. 未税采购单价(CNY/件)*<input v-model.number="legacyEditorUnitPrice" aria-label="未税采购单价" type="number" min="0.01" step="0.01" @input="legacyEditorPricingDirty=true"><small v-if="legacyEditorUnitPrice==null">未税单价待确认，请按供应商报价补充；不会将现有含票价当作未税价。</small></label>
      <label v-else>14. 基准采购单价(CNY/件)*<input v-model.number="editor.purchasePriceCny" type="number" min="0" step="0.01"></label>
      <label v-if="editor.dataSource!=='legacy_2026'">15. 阶梯价2起订量<input v-model.number="editor.tier2MinQty" type="number" min="1" step="1"></label><label v-if="editor.dataSource!=='legacy_2026'">16. 阶梯价2(CNY/件)<input v-model.number="editor.tier2PriceCny" type="number" min="0" step="0.01"></label>
      <label v-if="editor.dataSource!=='legacy_2026'">17. 阶梯价3起订量<input v-model.number="editor.tier3MinQty" type="number" min="1" step="1"></label><label v-if="editor.dataSource!=='legacy_2026'">18. 阶梯价3(CNY/件)<input v-model.number="editor.tier3PriceCny" type="number" min="0" step="0.01"></label>
      <label v-if="editor.dataSource!=='legacy_2026'">阶梯价4起订量<input v-model.number="editor.tier4MinQty" type="number" min="1" step="1"></label><label v-if="editor.dataSource!=='legacy_2026'">阶梯价4(CNY/件)<input v-model.number="editor.tier4PriceCny" type="number" min="0" step="0.01"></label>
      <label v-if="editor.dataSource!=='legacy_2026'">阶梯价5起订量<input v-model.number="editor.tier5MinQty" type="number" min="1" step="1"></label><label v-if="editor.dataSource!=='legacy_2026'">阶梯价5(CNY/件)<input v-model.number="editor.tier5PriceCny" type="number" min="0" step="0.01"></label>
      <label>19. 1件总运费(CNY)<input v-model.number="editor.singleFreightCny" type="number" min="0" step="0.01"></label><label>20. 10件总运费(CNY)<input v-model.number="editor.freight10Cny" type="number" min="0" step="0.01"><small>报价按此金额÷10分摊；旧数据留空时采用1件运费</small></label>
      <label>21. 100件总运费(CNY)<input v-model.number="editor.freight100Cny" type="number" min="0" step="0.01"></label><label>22. 是否包邮<select v-model="editor.freeShipping"><option value="">暂无数据</option><option>是</option><option>否</option></select></label>
      <label v-if="editor.dataSource==='legacy_2026'">23. 含票价(CNY/件，自动计算)<input :value="legacyEditorIncludedPrice?.toFixed(2) ?? ''" aria-label="含票价（自动计算）" type="text" readonly placeholder="待补齐未税单价和票点"><small>未税单价 ×（1＋票点），国内运费另计；报价不重复加票点。</small><small v-if="!legacyEditorPricingDirty && editor.legacyPriceMode!=='auto_tax'">当前保留原含票价；修改未税单价或票点后自动重算。</small><small v-if="editor.taxPoint===0">0票点时含票价等于未税价；报价另按现有规则加成1%。</small></label>
      <label v-else>23. 起步档含票价(CNY/件)<input v-model.number="editor.taxIncludedPriceCny" type="number" min="0" step="0.01"></label>
      <label>24. 票点（8%填写0.08）<input v-model.number="editor.taxPoint" aria-label="采购票点" type="number" min="0" max="1" step="0.001" @input="legacyEditorPricingDirty=true"></label><label>25. 票类型<select v-model="editor.invoiceType"><option v-if="editor.invoiceType" :value="editor.invoiceType">{{editor.invoiceType}}</option><option>专票13</option><option>专票10</option><option>专票3</option><option value="">暂无数据</option><option>普票</option><option>专票</option><option>不开票</option><option>收据</option><option>增值税专用发票</option><option>增值税普通发票</option></select></label>
      <label>含专票价(CNY/件，选填)<input v-model.number="editor.specialTaxIncludedPriceCny" aria-label="含专票价" type="number" min="0" max="1000000000" step="0.01" placeholder="可留空"></label>
      <label>专票点（选填，13%填写0.13）<input v-model.number="editor.specialTaxPoint" aria-label="专票点" type="number" min="0" max="1" step="0.001" placeholder="可留空"></label>
      <label>专票类型（选填）<input v-model="editor.specialInvoiceType" aria-label="专票类型" list="special-invoice-options" maxlength="200" placeholder="可留空，如专票13"><datalist id="special-invoice-options"><option value="专票" /><option value="专票13" /><option value="专票10" /><option value="专票3" /><option value="增值税专用发票" /></datalist></label>
      <p class="wide">专票三列独立保存。退税 FOB 优先使用这一组资料；全部留空时沿用原票据资料，缺项会持续提示核实。普通 FOB 按原含票价核对最低起订档。三类 FOB 选用的票点明确为 0 时，报价另加 1%，采购资料保持原值。</p>
      <FobInvoiceFields v-if="editor.dataSource==='standard'" class="wide" :record="editor" :price-signature="JSON.stringify([editor.specialTaxIncludedPriceCny,editor.specialTaxPoint,editor.specialInvoiceType,editor.invoiceType,editor.purchasePriceBasis,editor.taxIncludedPriceCny,editor.taxPoint,editor.minOrderQty,editor.purchasePriceCny,editor.tier2MinQty,editor.tier2PriceCny,editor.tier3MinQty,editor.tier3PriceCny,editor.tier4MinQty,editor.tier4PriceCny,editor.tier5MinQty,editor.tier5PriceCny])" /><label>26. 是否有货（选填）<input v-model="editor.stockStatus" list="purchase-stock-options" placeholder="可留空，或填写现货、预订、交期等说明"><datalist id="purchase-stock-options"><option value="有货" /><option value="无货" /><option value="待确认" /><option value="定制款" /></datalist><small>仅供参考，不影响报价资格</small></label><label class="wide">27. 备注<textarea v-model="editor.notes"></textarea></label>
      <label class="wide">27. 工厂信息<textarea v-model="editor.factoryInfo"></textarea></label><label>28. 货源链接1<input v-model="editor.sourceLink1"></label><label>29. 货源链接2<input v-model="editor.sourceLink2"></label>
      <label>30. 货源链接3<input v-model="editor.sourceLink3"></label><label>31. 相似货源<input v-model="editor.similarSource"></label><label class="wide">32. 审核备注<textarea v-model="editor.auditNotes"></textarea></label>
    </fieldset>
    <footer v-if="entrySource!=='fob'"><button :disabled="entryBusy" v-if="editingOriginalSku" @click="historySku=editingOriginalSku">修改记录</button><button :disabled="entryBusy" @click="closeEditor">取消</button><button v-if="editingOriginalSku || entryMethod==='manual'" :disabled="entryBusy" @click="saveEditor">{{ editorSaving ? '保存中…' : '保存资料' }}</button><button v-if="editor.catalogState==='pending_template'" class="primary" :disabled="entryBusy" @click="promoteEditor">{{ editor.dataSource==='legacy_2026' ? '确认可参与报价' : '确认转正式' }}</button></footer>
    <div v-if="confirmEditorClose" class="entry-discard" role="alert">关闭将丢弃尚未保存的资料。<button @click="confirmEditorClose=false">继续填写</button><button @click="editor=null;confirmEditorClose=false">丢弃并关闭</button></div>
  </section></div>

  <div v-if="previewImage" class="image-preview" @click.self="previewImage=null"><button @click="previewImage=null">×</button><figure><img :src="previewImage.src"><figcaption>{{ previewImage.title }}</figcaption></figure></div>
  </template>
  <Transition name="toast"><div v-if="notice" class="toast">{{ notice }}</div></Transition>
</template>

<style scoped>
.purchase-heading{display:flex;align-items:end;justify-content:space-between;margin-bottom:22px}.purchase-heading p,.modal>small{margin:0 0 7px;color:#d87600;font-size:10px;font-weight:900;letter-spacing:.18em}.purchase-heading h1{margin:0 0 8px;font-size:29px}.purchase-heading span,.modal>p{color:#74808a;font-size:13px}.heading-actions{display:flex;flex-wrap:wrap;justify-content:flex-end;gap:10px}.heading-actions a,.heading-actions button,.primary{box-sizing:border-box;height:40px;padding:0 16px;border:1px solid #ff9900;border-radius:8px;background:#fff;color:#a96000;font-size:12px;font-weight:900;text-decoration:none;line-height:38px}.heading-actions .active{background:#fff2df;box-shadow:inset 0 0 0 1px #ff9900}.heading-actions .primary,.primary{border:0;background:#ff9900;color:#17212b}.heading-actions .legacy-import{border-color:#7659c3;background:#f5f1ff;color:#5a3ca5}.stats{display:grid;grid-template-columns:repeat(4,1fr);gap:16px;margin-bottom:16px}.stats article{display:grid;gap:5px;padding:16px 18px;border:1px solid #dfe5e9;border-radius:10px;background:#fff}.stats small,.stats span{color:#7c8790;font-size:11px}.stats b{font-size:25px}.orange{color:#d87600!important}.toolbar{display:flex;align-items:center;gap:10px;margin-bottom:12px;padding:12px 14px;border:1px solid #dfe5e9;border-radius:9px;background:#fff}.toolbar label{display:flex;align-items:center;width:360px;height:36px;gap:7px;border:1px solid #dce3e8;border-radius:6px;padding:0 10px;color:#77838d}.toolbar input{width:100%;border:0;outline:0}.toolbar button{height:36px;border:1px solid #dce3e8;border-radius:6px;background:#fff;color:#596771}.toolbar .result-link{border-color:#ffb452;color:#a96000}.toolbar>span{margin-left:auto;color:#78858f;font-size:11px}.table-card{overflow:auto;border:1px solid #dfe5e9;border-radius:10px;background:#fff}.table-card table{width:100%;min-width:1180px;border-collapse:collapse}.table-card th{padding:12px 14px;background:#f7f9fa;color:#71808a;font-size:10px;text-align:left}.table-card td{padding:13px 14px;border-top:1px solid #e8ecef;font-size:11px;vertical-align:middle}.table-card td>small,.table-card td>span,.table-card td>b{display:block;margin-top:4px}.product{display:flex;align-items:center;min-width:220px;gap:10px}.product>button{display:grid;place-items:center;width:48px;height:48px;flex:0 0 48px;border:0;border-radius:8px;overflow:hidden;background:#fff1da;color:#a96000;font-style:normal;font-weight:900}.product img{width:100%;height:100%;object-fit:cover}.product span{display:grid;gap:3px}.product span small{color:#87939c}.product span em{width:max-content;padding:3px 6px;border-radius:9px;background:#fff0d8;color:#b56600;font-size:8px;font-style:normal}.product span .source-badge{background:#eee8ff;color:#5f42a8}.quote-blocked{max-width:190px;color:#a95c00!important;line-height:1.45}.price{color:#c56d00;font-size:15px}.table-card td>em{display:inline-block;padding:5px 8px;border-radius:10px;font-size:9px;font-style:normal}.table-card td>em.ready{background:#e8f7ee;color:#16824e}.table-card td>em.warn{background:#fff1de;color:#b46800}.actions{white-space:nowrap}.actions button{border:0;background:none;color:#a96000;font-weight:800}.empty{display:grid;justify-items:center;gap:7px;padding:70px;color:#7f8b94}.mask{position:fixed;z-index:60;inset:0;overflow:auto;padding:35px;background:rgba(17,24,39,.45);backdrop-filter:blur(3px)}.modal{position:relative;box-sizing:border-box;width:min(980px,96vw);margin:auto;padding:25px;border-radius:12px;background:#fff;box-shadow:0 24px 70px rgba(17,24,39,.25)}.modal h2{margin:4px 0 6px}.close{position:absolute;top:15px;right:16px;border:0;background:none;font-size:24px}.modal footer{display:flex;justify-content:flex-end;gap:10px;margin-top:20px;padding-top:16px;border-top:1px solid #e3e8eb}.modal footer button{height:40px;padding:0 18px;border:1px solid #dce3e8;border-radius:7px;background:#fff;font-weight:800}.modal footer .primary{border:0;background:#ff9900}.import-stats{display:grid;grid-template-columns:repeat(6,1fr);gap:8px;margin:18px 0}.import-stats span{display:grid;gap:4px;padding:12px;border-radius:8px;background:#f6f8f9;color:#74808a;font-size:10px}.import-stats b{color:#17212b;font-size:20px}.issues{max-height:330px;overflow:auto;border:1px solid #e3e8eb;border-radius:8px}.issues>b,.issues>p,.issues article{display:block;padding:10px 13px}.issues article{display:grid;grid-template-columns:150px 1fr;border-top:1px solid #edf0f2;font-size:10px}.issues article em{color:#b56700;font-style:normal;font-weight:800}.detail-images{display:flex;gap:12px;margin:16px 0}.detail-images button{display:grid;gap:5px;border:1px solid #e1e6e9;border-radius:8px;background:#fff;padding:8px}.detail-images img{width:110px;height:110px;object-fit:cover}.detail-images span{font-size:10px}.detail-grid{display:grid;grid-template-columns:repeat(3,1fr);max-height:53vh;overflow:auto;border:1px solid #e2e7ea;border-radius:8px}.detail-grid>div{min-height:48px;padding:10px 12px;border-right:1px solid #edf0f2;border-bottom:1px solid #edf0f2}.detail-grid .wide{grid-column:span 3}.detail-grid small{color:#85919a}.detail-grid p{margin:6px 0 0;word-break:break-word}.detail-grid a{display:block;margin-top:6px;color:#a96000}.editor-modal{width:min(1040px,96vw)}.form-grid{display:grid;grid-template-columns:1fr 1fr;gap:12px;max-height:62vh;overflow:auto;margin-top:17px;padding-right:7px}.form-grid label{display:grid;gap:6px;color:#4e5c66;font-size:11px}.form-grid .wide{grid-column:1/-1}.form-grid input,.form-grid select,.form-grid textarea{box-sizing:border-box;width:100%;min-height:38px;border:1px solid #dce3e8;border-radius:6px;padding:8px;font:inherit}.form-grid textarea{min-height:70px;resize:vertical}.form-grid input.alert{border-color:#f29a23;background:#fff9ef}.upload{display:flex;align-items:center;gap:10px;padding:8px;border:1px dashed #d9e0e5;border-radius:7px}.upload img{width:75px;height:75px;border-radius:6px;object-fit:cover}.upload button{border:0;background:none;color:#d24c43}.generated-warning{margin-top:14px;padding:10px 12px;border:1px solid #f6c779;border-radius:7px;background:#fff7e8;color:#a75c00;font-size:11px;font-weight:800}.image-preview{position:fixed;z-index:90;inset:0;display:grid;place-items:center;background:rgba(8,14,20,.82)}.image-preview>button{position:absolute;top:25px;right:30px;border:0;background:none;color:#fff;font-size:30px}.image-preview figure{margin:0;text-align:center}.image-preview img{max-width:82vw;max-height:78vh;border-radius:10px}.image-preview figcaption{margin-top:10px;color:#fff}.toast{position:fixed;right:25px;bottom:25px;z-index:100;padding:13px 18px;border-radius:8px;background:#17212b;color:#fff;font-size:12px}.toast-enter-active,.toast-leave-active{transition:.2s}.toast-enter-from,.toast-leave-to{opacity:0;transform:translateY(7px)}@media(max-width:850px){.purchase-heading{align-items:start;flex-direction:column;gap:15px}.heading-actions{flex-wrap:wrap}.stats{grid-template-columns:1fr 1fr}.toolbar{flex-wrap:wrap}.toolbar label{width:100%}.toolbar>span{margin-left:0}.import-stats{grid-template-columns:repeat(3,1fr)}.detail-grid{grid-template-columns:1fr 1fr}.detail-grid .wide{grid-column:span 2}.form-grid{grid-template-columns:1fr}.form-grid .wide{grid-column:auto}}
.purchase-tiers{display:grid;min-width:158px;gap:4px}.purchase-tiers span{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:5px 7px;border-radius:6px;background:#f4f6f7}.purchase-tiers span.base{background:#fff1db}.purchase-tiers small{color:#687681;font-size:9px;white-space:nowrap}.purchase-tiers b{color:#bd6800;font-size:11px;white-space:nowrap}.no-data{color:#929da5}
.duplicate-groups{display:grid;gap:9px;margin:12px 0;padding:12px;border:1px solid #f0c36f;border-radius:8px;background:#fff9ed}.duplicate-groups>b{color:#925600;font-size:11px}.duplicate-groups fieldset{display:flex;align-items:center;gap:16px;margin:0;padding:9px 11px;border:1px solid #eadfc9;border-radius:7px;background:#fff}.duplicate-groups legend{padding:0 6px;color:#17212b;font-size:11px;font-weight:900}.duplicate-groups label{display:flex;align-items:center;gap:5px;color:#5d6871;font-size:10px}
.issues .blocking{margin:0;border-top:1px solid #f3c7c3;background:#fff1ef;color:#b62f27;font-weight:800}.issues article.error{background:#fff8f7}.issues article.error em{color:#c4362d}.primary:disabled{cursor:not-allowed;opacity:.5}
.import-mode{display:grid;gap:6px;margin:12px 0;padding:12px;border:1px solid #f1d19a;border-radius:8px;background:#fff8eb;color:#6c5b42;font-size:11px}.import-mode select{height:36px;border:1px solid #dfc392;border-radius:6px;background:#fff;padding:0 9px}.import-mode small{color:#a35f00}
.pagination{display:flex;min-width:1180px;align-items:center;justify-content:space-between;gap:18px;padding:14px 16px;border-top:1px solid #e3e8eb;background:#fafbfc;color:#74808a;font-size:11px}.pagination nav{display:flex;align-items:center;gap:6px}.pagination button{min-width:32px;height:32px;padding:0 10px;border:1px solid #dce3e8;border-radius:6px;background:#fff;color:#596771;font-size:11px;font-weight:800}.pagination button.active{border-color:#ff9900;background:#ff9900;color:#17212b}.pagination button:disabled{cursor:not-allowed;opacity:.42}.pagination nav i{display:grid;width:24px;place-items:center;color:#9aa4ac;font-style:normal}.pagination label{display:flex;align-items:center;gap:7px}.pagination select{height:32px;border:1px solid #dce3e8;border-radius:6px;background:#fff;padding:0 8px;color:#596771}
.task-center-modal{width:min(1180px,97vw)}.task-center-grid{display:grid;grid-template-columns:280px 1fr;min-height:520px;margin-top:18px;border:1px solid #dfe5e9;border-radius:9px;overflow:hidden}.job-list{overflow:auto;border-right:1px solid #dfe5e9;background:#f7f9fa}.job-list>button{display:grid;width:100%;gap:5px;padding:14px;border:0;border-bottom:1px solid #e5eaed;background:transparent;text-align:left}.job-list>button.active{background:#fff3df;box-shadow:inset 3px 0 #ff9900}.job-list span,.job-list small{color:#74808a;font-size:10px}.job-detail{min-width:0;padding:20px}.job-detail>header{display:flex;align-items:center;justify-content:space-between}.job-detail>header>div{display:grid;gap:7px}.job-detail>header strong{font-size:28px}.job-status{width:max-content;padding:4px 8px;border-radius:10px;background:#edf1f3;color:#596771;font-size:10px}.job-status.ready,.job-status.completed{background:#e7f6ec;color:#16764a}.job-status.failed,.job-status.completed-with-errors{background:#fff0e7;color:#ad5700}.progress{height:8px;margin:15px 0;border-radius:8px;overflow:hidden;background:#edf1f3}.progress i{display:block;height:100%;background:#ff9900;transition:width .25s}.job-stats{display:grid;grid-template-columns:repeat(6,1fr);gap:8px}.job-stats span{display:grid;gap:4px;padding:10px;border-radius:7px;background:#f6f8f9;color:#74808a;font-size:9px}.job-stats b{color:#17212b;font-size:18px}.job-error{padding:10px;border-radius:6px;background:#fff0ee;color:#b3362e}.image-part-upload{display:flex;align-items:center;gap:10px;margin:14px 0;padding:12px;border:1px dashed #d8dfe4;border-radius:7px}.image-part-upload label{display:flex;align-items:center;gap:7px}.image-part-upload input{width:70px;height:30px;border:1px solid #d7dee3}.image-part-upload button,.row-filter button,.row-filter a{height:32px;padding:0 10px;border:1px solid #dce3e8;border-radius:5px;background:#fff;color:#596771;text-decoration:none;line-height:30px}.image-part-upload small{margin-left:auto;color:#7b8790}.image-part-list{display:flex;max-height:100px;gap:6px;overflow:auto}.image-part-list button{display:grid;min-width:115px;gap:3px;padding:7px;border:1px solid #dfe5e9;border-radius:6px;background:#f7f9fa;text-align:left}.image-part-list button.completed{border-color:#bfe4ce;background:#edf9f1}.image-part-list button.failed{border-color:#f0c5aa;background:#fff4ec;cursor:pointer}.image-part-list span,.image-part-list small{font-size:9px;color:#74808a}.image-part-list small{max-width:160px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.row-filter{display:flex;gap:7px;margin:14px 0}.row-filter button.active{border-color:#ff9900;color:#a96000}.row-filter a{margin-left:auto}.job-rows{max-height:180px;overflow:auto;border:1px solid #e2e7ea;border-radius:7px}.job-rows article{display:grid;gap:4px;padding:9px 11px;border-top:1px solid #edf0f2;font-size:10px}.job-rows article:first-child{border-top:0}.job-rows span{color:#a34c00}.action-confirm{display:flex;flex-wrap:wrap;align-items:center;justify-content:flex-end;gap:8px;margin-top:15px;padding:12px;border-radius:7px;background:#fff4df}.action-confirm span{margin-right:auto;font-weight:800}.action-confirm button{height:34px;padding:0 12px;border:1px solid #dce3e8;border-radius:5px;background:#fff}.action-confirm .primary{border:0;background:#ff9900}.async-duplicate-groups{display:grid;width:100%;gap:7px;padding-bottom:10px;border-bottom:1px solid #efd9af}.async-duplicate-groups fieldset{display:flex;gap:14px;margin:0;padding:7px;border:1px solid #eadfc9;border-radius:6px;background:#fff}.async-duplicate-groups legend{font-size:10px;font-weight:900}.async-duplicate-groups label{font-size:10px}@media(max-width:900px){.task-center-grid{grid-template-columns:1fr}.job-list{max-height:180px;border-right:0;border-bottom:1px solid #dfe5e9}.job-stats{grid-template-columns:repeat(3,1fr)}}
.upload-status{position:relative;display:grid;grid-template-columns:1fr auto;gap:7px;margin:-8px 0 16px;padding:13px 15px;border:1px solid #efc477;border-radius:9px;background:#fff9ed}.upload-status div:first-child{display:grid;gap:3px}.upload-status span,.upload-status strong{font-size:10px;color:#6f7b84}.upload-status .progress{grid-column:1/-1;margin:0}.upload-status button{position:absolute;right:12px;bottom:10px;border:0;background:none;color:#a96000;font-weight:800}.parse-summary{padding:8px 10px;border-radius:6px;background:#f7f9fa;color:#62707a;font-size:10px}.sheet-summaries{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:7px;max-height:150px;overflow:auto;margin:10px 0}.sheet-summaries article{display:grid;gap:3px;padding:9px;border:1px solid #dfe5e9;border-radius:7px}.sheet-summaries article.skipped{background:#f6f8f9;color:#78848d}.sheet-summaries span,.sheet-summaries small{overflow:hidden;text-overflow:ellipsis;color:#74808a;font-size:9px}
.actions{white-space:nowrap}.actions button+button{margin-left:4px}.actions button:disabled{cursor:not-allowed;opacity:.45}.danger-link{color:#c43f36!important}.product-action-modal{width:min(580px,96vw)}.action-warning{margin:16px 0;padding:13px 14px;border:1px solid #f1d19a;border-radius:8px;background:#fff8eb;color:#775628;line-height:1.6}.action-warning.danger{border-color:#edc0bc;background:#fff3f1;color:#a6322a}.reference-grid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin:14px 0}.reference-grid span{display:grid;gap:5px;padding:11px;border-radius:7px;background:#f5f7f8;color:#74808a;font-size:10px}.reference-grid b{color:#17212b;font-size:20px}.rollback-hint{padding:10px 12px;border-left:3px solid #ff9900;background:#fff8ea;color:#8a570d;font-size:11px}.delete-confirmation{display:grid;gap:7px;margin-top:16px;color:#45535e;font-size:11px;font-weight:800}.delete-confirmation input{box-sizing:border-box;width:100%;height:40px;border:1px solid #d9e0e5;border-radius:7px;padding:0 10px;font:inherit;text-transform:uppercase}.delete-confirmation input:focus{border-color:#dc4b41;outline:2px solid rgba(220,75,65,.12)}.delete-loading{display:grid;place-items:center;min-height:120px;color:#74808a}.modal footer .danger-button{border-color:#c43f36;background:#c43f36;color:#fff}.modal footer button:disabled{cursor:not-allowed;opacity:.45}@media(max-width:600px){.reference-grid{grid-template-columns:repeat(2,1fr)}}
.append-import-help{margin:-6px 0 10px;padding:11px 14px;border:1px solid #dfe5e9;border-radius:8px;background:#f8fafb;color:#65727c;font-size:11px;line-height:1.7}.append-import-help>b{margin-right:10px;color:#35434e}.legacy-import-help{margin:0 0 18px;padding:11px 14px;border:1px solid #d9cafa;border-radius:8px;background:#f8f5ff;color:#675687;font-size:11px;line-height:1.7}.legacy-import-help>b{margin-right:10px;color:#543b92}.upload-status em,.job-select em,.task-source-badge{display:inline-block;padding:3px 6px;border-radius:9px;background:#eee8ff;color:#5f42a8;font-size:8px;font-style:normal}.continuation-summary{margin:14px 0;padding:13px;border:1px solid #c9dfd2;border-radius:8px;background:#f5faf7;color:#486254;font-size:11px;line-height:1.6}.continuation-summary>header{display:flex;flex-wrap:wrap;justify-content:space-between;gap:8px}.continuation-summary>header>span,.continuation-summary>small{color:#6b8073;font-size:10px}.continuation-summary p{margin:8px 0}.continuation-summary.blocked{border-color:#edc0bc;background:#fff7f5}.continuation-blocked{color:#a6322a}.continuation-empty{font-weight:700;color:#16764a}.continuation-sheets{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;max-height:220px;overflow:auto;margin:10px 0}.continuation-sheets article{display:grid;gap:3px;padding:10px;border:1px solid #dbe7df;border-radius:7px;background:#fff}.continuation-sheets b{overflow-wrap:anywhere;color:#354a3e}.continuation-sheets span,.continuation-sheets small{font-size:10px}.row-filter{flex-wrap:wrap}.job-row-pages{display:flex;align-items:center;justify-content:flex-end;gap:8px;margin-top:8px;color:#74808a;font-size:10px}.job-row-pages>span{margin-right:auto}.job-row-pages>button{padding:5px 8px;border:1px solid #dce3e8;border-radius:5px;background:#fff;color:#596771}.job-row-pages>button:disabled{opacity:.45;cursor:not-allowed}@media(max-width:600px){.continuation-sheets{grid-template-columns:1fr}.job-row-pages{flex-wrap:wrap}.row-filter a{margin-left:0}}
.job-stats.with-sku-backfill{grid-template-columns:repeat(7,minmax(0,1fr))}.confirm-counts{width:100%;margin:0 0 5px;color:#805819;font-size:11px;font-weight:700}@media(max-width:900px){.job-stats.with-sku-backfill{grid-template-columns:repeat(3,minmax(0,1fr))}}
.product{gap:12px}.product>span{min-width:0;max-width:260px;gap:4px}.product>span>b{font-size:13px;font-weight:650;line-height:1.35}.product>span .product-sku{font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:11px;color:#607185;overflow-wrap:anywhere}.product>span>small:last-child{font-size:10px;color:#7c8b9b}
.job-list .job-list-tabs{display:flex;gap:4px;padding:10px;background:#fff;position:sticky;top:0;z-index:1}.job-list .job-list-tabs button{flex:1;padding:8px 6px;border:0;border-radius:6px;background:#f0f3f6;color:#617182;font-size:12px}.job-list .job-list-tabs button.selected{background:#fff0d8;color:#a96000;font-weight:700}
.job-list-meta{display:flex;align-items:center;justify-content:space-between;padding:0 12px 8px;color:#7c8b9b;font-size:11px}.job-list-meta button{border:0;background:none;color:#617182}
.job-list-item{padding:0 0 8px;border-top:1px solid #e1e7ed}.job-list-item.active{background:#fff5e6}.job-list .job-select{display:grid;gap:5px;width:100%;padding:14px 14px 8px;border:0;background:none;text-align:left}.job-select b,.task-source-name{overflow-wrap:anywhere}.job-select span,.job-select small{color:#738191;font-size:10px}.job-list .job-maintenance{margin-left:14px;padding:4px 7px;border:1px solid #dce3e8;border-radius:5px;background:white;color:#7b5a36;font-size:11px}.job-list button:disabled{opacity:.45;cursor:not-allowed}
.job-pagination{display:flex;align-items:center;justify-content:space-between;gap:5px;padding:12px 8px;background:white;font-size:11px}.job-pagination button{padding:5px;border:1px solid #dce3e8;border-radius:5px;background:white;color:#617182}.archived-task-note{padding:12px;border-radius:7px;background:#f0f4f8;color:#52667c;font-size:12px}.task-removal-mask{z-index:1300}
.task-center-grid{height:min(650px,calc(100vh - 235px));min-height:350px}.job-list{display:flex;flex-direction:column;overflow:hidden}.job-list-items{flex:1;min-height:0;overflow:auto}.job-detail{min-width:0;overflow:auto}.job-list-tabs,.job-list-meta,.job-pagination{flex-shrink:0}.job-select:focus-visible,.job-maintenance:focus-visible{outline:2px solid #d78a23;outline-offset:-2px}@media(max-width:900px){.task-center-grid{height:auto}.job-list{height:260px;max-height:260px}.job-detail{max-height:60vh}}
.heading-actions .new-import{border-color:#2f8b63;background:#f1faf5;color:#1d714d}.product span .source-badge{background:#e7f6ed;color:#17794f}.product span .source-badge.legacy{background:#eee8ff;color:#5f42a8}.append-import-help{border-color:#cfe6d9;background:#f4fbf7;color:#557266}.append-import-help>b{color:#236646}.upload-status em,.job-select em,.task-source-badge{background:#e7f6ed;color:#17794f}.upload-status em.legacy,.job-select em.legacy,.task-source-badge.legacy{background:#eee8ff;color:#5f42a8}
.table-card table{table-layout:fixed;min-width:1380px}
.col-product{width:220px}.col-price{width:220px}.col-weight{width:130px}.col-freight{width:225px}.col-status{width:120px}.col-actions{width:245px}
.table-card th{white-space:nowrap}
.table-card td{line-height:1.5;overflow-wrap:anywhere}
.table-card .product{min-width:0}.product span{min-width:0}
.weight-cell>b,.weight-cell>small:last-child,.freight-cell>small,.table-card td>em.ready{white-space:nowrap}
.table-card .description-cell{overflow-wrap:anywhere;word-break:normal}
.table-card .actions{white-space:normal}.actions button{white-space:nowrap;line-height:1.8}
.entry-source-options{display:grid;grid-template-columns:repeat(3,1fr);gap:10px;margin:15px 0 10px}.entry-source-options button{padding:12px;text-align:left;border:1px solid #dce3e8;border-radius:7px;background:#fff;color:#273540;font-weight:800}.entry-source-options small{display:block;margin-top:4px;color:#74818b;font-size:11px;font-weight:400;letter-spacing:0}.entry-source-options button[aria-pressed=true]{border-color:#ed9b30;background:#fff8ec;box-shadow:inset 0 0 0 1px #ed9b30}.entry-source-help{font-size:11px!important;color:#72818b!important;margin:8px 0 14px!important}.entry-methods{display:flex;gap:22px;border-bottom:1px solid #e2e7eb;margin-bottom:14px}.entry-methods button{padding:9px 0;border:0;border-bottom:2px solid transparent;background:#fff;color:#71808d}.entry-methods button[aria-pressed=true]{color:#b26a07;border-bottom-color:#ee941c}.entry-file-panel{padding:24px;border:1px dashed #d3dce2;border-radius:8px;background:#fafbfc;text-align:center}.entry-file-panel p{font-size:12px;color:#74818b}.entry-file-panel input{max-width:100%}.entry-discard{padding:12px;margin-top:12px;border-radius:6px;background:#fff3df;font-size:12px}.entry-discard button{margin-left:8px}.editor-modal .entry-source-options button:disabled{opacity:.5}@media(max-width:600px){.entry-source-options{gap:5px}.entry-source-options button{padding:9px 6px;font-size:12px}.entry-source-options small{font-size:10px}}
.toolbar{flex-wrap:wrap}.toolbar .date-filter{display:flex;align-items:center;gap:6px;flex-wrap:nowrap;flex-shrink:0;max-width:100%;overflow-x:auto;color:#596771;font-size:12px;white-space:nowrap}.toolbar .date-filter input{box-sizing:border-box;width:132px;min-height:32px;flex-shrink:0;padding:4px 6px;border:1px solid #dce3e8;border-radius:6px;background:#fff;font:inherit}.toolbar .sku-download{box-sizing:border-box;display:inline-flex;align-items:center;justify-content:center;flex-shrink:0;height:28px;padding:0 8px;border:1px solid #ffb452;border-radius:5px;background:#fff7eb;color:#a96000;font-size:11px;font-weight:700;white-space:nowrap;text-decoration:none}.toolbar button:disabled{opacity:.5;cursor:not-allowed}.filter-message{margin:0 0 12px;color:#74808a;font-size:12px}.filter-message.error{color:#b42318}.toolbar label{flex:1 1 240px;min-width:180px;max-width:360px;box-sizing:border-box}
</style>

<style scoped>
fieldset.form-grid{border:0;margin:17px 0 0;min-width:0;padding:0 7px 0 0}
.editor-modal{max-width:100%}
.editor-modal button:disabled{cursor:wait;opacity:.6}
@media(max-width:600px){.editor-modal{padding:16px}.editor-modal footer{flex-wrap:wrap}}
</style>

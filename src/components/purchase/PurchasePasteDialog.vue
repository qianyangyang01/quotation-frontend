<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { lastPasteIssue, startPasteCheck } from '@/services/pasteDiagnostics'
import { applyPurchasePaste, emptyPurchasePasteRow, SPECIAL_PURCHASE_PASTE_COLUMNS, SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS, PURCHASE_PASTE_LIMIT, validatePurchasePaste, syncPasteFreeShipping, type PurchasePastePatch } from '@/data/purchasePaste'
import { readAutoPurchaseClipboardResult } from '@/data/purchaseClipboardAuto'
import { previewPurchasePaste, confirmPurchasePaste, type PastePreview, type PasteSavedCounts, type PasteSkipped } from '@/services/purchasePaste'

const props = defineProps<{ unified?: boolean }>()
const columns = computed(() => props.unified ? SPECIAL_UNIFIED_PURCHASE_PASTE_COLUMNS : SPECIAL_PURCHASE_PASTE_COLUMNS)
const emptyRow = () => emptyPurchasePasteRow(columns.value)
const emit = defineEmits<{ close: []; saved: [counts: PasteSavedCounts] }>()
const grid = ref(Array.from({ length: 10 }, emptyRow))
const selected = ref({ row: 0, col: 0 })
const busy = ref(false)
const message = ref('')
const confirmClose = ref(false)
const savedShareText = ref('')
const savedCount = ref(0)
const copying = ref(false)
const showCopyFallback = ref(false)
const check = computed(() => validatePurchasePaste(grid.value, true, columns.value))
const pending = ref<{ preview: PastePreview; rows: PurchasePastePatch[]; skipped: PasteSkipped[] } | null>(null)
const previewCounts = computed(() => ({
  added: pending.value?.preview.rows.filter(row => row.action === 'create').length || 0,
  updated: pending.value?.preview.rows.filter(row => row.action === 'update').length || 0,
  unchanged: pending.value?.preview.rows.filter(row => row.action === 'unchanged').length || 0,
}))
function displayValue(value: unknown, field: string) {
  if (value == null || value === '') return '（空）'
  return (field === 'taxPoint' || field === 'specialTaxPoint') && typeof value === 'number' ? `${Number((value * 100).toFixed(8))}%` : String(value)
}
const errors = computed(() => new Map(check.value.issues.map(issue => [`${issue.row}:${issue.column}`, issue.message])))
const table = ref<HTMLElement | null>(null)
onMounted(() => focusCell(0, 0))
function paste(event: ClipboardEvent, row: number, col: number) {
  event.preventDefault()
  if (busy.value || pending.value) return
  try {
    if (!event.clipboardData) throw new Error('未读取到剪贴板内容，请重新复制单元格区域')
    const result = readAutoPurchaseClipboardResult(event.clipboardData, col, columns.value)
    const { rows: cells, skippedImageColumns } = result
    grid.value = applyPurchasePaste(grid.value, cells, row, col, columns.value)
    if ('sparseOffers' in result) {
      message.value = '已按整行识别 SKU、类别和货源链接1，空白字段保留原值。请在预览中核对类别和网址。'
      return
    }
    message.value = cells.length ? `已粘贴${cells.length}行${skippedImageColumns ? '，已过滤前3列图片/空白列' : ''}，空白单元格已跳过并保留列位置` : '剪贴板中没有表格文字'
  } catch (error) { message.value = error instanceof Error ? error.message : '粘贴失败' }
}
function focusCell(row: number, col: number) {
  const input = table.value?.querySelector<HTMLInputElement>(`[data-cell="${row}:${col}"]`)
  input?.focus(); input?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' })
}
function move(event: KeyboardEvent, row: number, col: number) {
  if (event.key === 'Enter') { event.preventDefault(); focusCell(Math.min(grid.value.length - 1, row + (event.shiftKey ? -1 : 1)), col) }
}
function close() { if (busy.value) return; if (pending.value) { pending.value = null; return }; if (grid.value.some(row => row.some(cell => cell.trim()))) confirmClose.value = true; else emit('close') }
async function copySaved() {
  if (!savedShareText.value || busy.value || copying.value) return
  copying.value = true
  try {
    await navigator.clipboard.writeText(savedShareText.value)
    showCopyFallback.value = false
    message.value = `已复制上次成功新增/更新的${savedCount.value}条SKU和品类，可直接粘贴给业务员`
  } catch {
    showCopyFallback.value = true
    message.value = '浏览器未允许自动复制，请选中下方内容，按 Ctrl + C 复制'
  } finally { copying.value = false }
}
const checking = ref(false)
const lastIssue = ref(lastPasteIssue())
let activeCheck: ReturnType<typeof startPasteCheck> | undefined
let deadline: ReturnType<typeof setTimeout> | undefined
let progress: ReturnType<typeof setInterval> | undefined

function finishCheck() {
  clearTimeout(deadline)
  clearInterval(progress)
  activeCheck = undefined
  checking.value = busy.value = false
}
function stopCheck(reason: '取消' | '超时') {
  const attempt = activeCheck
  if (!attempt) return
  finishCheck()
  attempt.controller.abort()
  lastIssue.value = attempt.record(reason)
  const cause = reason === '取消' ? '已取消校验' : attempt.stage() + '超时（15 秒）'
  message.value = cause + '。资料已保留，尚未保存，可重新预览。'
}
onBeforeUnmount(() => { if (activeCheck) stopCheck('取消') })

async function save() {
  if (!check.value.canSave || busy.value || pending.value) return
  const rows = check.value.records
  const skipped = [...check.value.skippedRows]
  const attempt = startPasteCheck(props.unified)
  activeCheck = attempt
  checking.value = busy.value = true
  message.value = '正在校验并预览，请稍候…'
  progress = setInterval(() => {
    const seconds = Math.floor(attempt.elapsed() / 1000)
    if (activeCheck === attempt && seconds >= 5) {
      message.value = attempt.stage() + '，已等待 ' + seconds + ' 秒。累计等待 15 秒将停止校验，已填资料会保留。'
    }
  }, 1000)
  deadline = setTimeout(() => { if (activeCheck === attempt) stopCheck('超时') }, 15_000)
  try {
    const preview = await previewPurchasePaste(rows, props.unified, attempt.controller.signal, attempt.trace)
    if (activeCheck !== attempt) return
    pending.value = { preview, rows, skipped }
    message.value = '请核对新增和更新内容，确认后统一保存。'
    finishCheck()
    await nextTick()
    if (attempt.elapsed() >= 5000) lastIssue.value = attempt.record('较慢')
  } catch (error) {
    if (activeCheck !== attempt) return
    finishCheck()
    const cause = error instanceof TypeError ? attempt.stage() + '时连接失败'
      : error instanceof DOMException ? '校验中断'
      : error instanceof Error ? error.message : '预览失败'
    message.value = cause + '。资料已保留，尚未保存。'
    if ((error as { status?: number } | null)?.status !== 422) lastIssue.value = attempt.record('失败')
  }
}
async function confirmSave() {
  if (!pending.value || busy.value) return
  const snapshot = pending.value
  busy.value = true; message.value = '正在保存，请稍候…'
  try {
    const result = await confirmPurchasePaste(snapshot.rows, snapshot.preview.rows.map(row => row.expected), props.unified)
    const saved = [...result.added, ...result.updated]
    const skipped = [...snapshot.skipped, ...result.skipped]
    const counts = { added: result.added.length, updated: result.updated.length, unchanged: result.unchanged.length, skipped: skipped.length }
    savedShareText.value = saved.map(record => [record.sku, record.category].map(value => String(value || '').replace(/[\t\r\n]+/g, ' ')).join('\t')).join('\n')
    savedCount.value = saved.length
    showCopyFallback.value = false
    grid.value = Array.from({ length: 10 }, emptyRow)
    pending.value = null
    message.value = `已成功新增${counts.added}条，更新${counts.updated}条，无变化${counts.unchanged}条，同批重复跳过${counts.skipped}条；更新已计入修改记录。`
    emit('saved', counts)
  } catch (error) {
    pending.value = null
    message.value = error instanceof DOMException && (error.name === 'TimeoutError' || error.name === 'AbortError')
      ? '保存响应超时，数据已保留。请重新预览核对实际结果，再确认保存；已生效且相同的数据会显示无变化。'
      : `${error instanceof Error ? error.message : '保存失败'}。数据已保留，请重新预览并确认。`
  }
  finally { busy.value = false }
}
</script>

<template>
  <Teleport to="body">
    <div class="paste-overlay" @keydown.esc.prevent="close">
      <section class="paste-dialog" role="dialog" aria-modal="true" aria-labelledby="paste-title">
        <header><div><h2 id="paste-title">{{ unified ? '统一粘贴采购资料（五档）' : '采购粘贴新增/更新' }}</h2><p>复制整行后直接按 Ctrl + V，自动识别新旧模板、过滤前3列图片及末尾空列，无需选择列序。支持带表头粘贴；非标准列序或多余业务列请连同表头复制。</p></div><button :disabled="busy" aria-label="关闭采购粘贴" @click="close">×</button></header>
        <p v-if="unified" class="paste-help">2026旧数据沿用原资料类型和价格规则；含票价资料保留原价格口径，更新不会自动切换 FOB 来源。未税新数据供普通与 FOB 报价共用。第四、第五档可留空；填写时数量与单价须成对、逐档递增。普通报价保留原采购票点与运费规则，退税 FOB 优先使用新专票三列，普通 FOB 使用原含票价核对最低起订档；均按百件运费均摊；使用共用资料进行 FOB 报价需填写100件总运费或明确包邮。</p><a v-if="unified" class="paste-template-link" href="/templates/采购统一五档模板.xlsx" download>下载统一五档模板</a><div class="paste-tools"><span>自动识别列序</span><span>当前：第{{ selected.row + 1 }}行 · {{ columns[selected.col]?.[0] }}</span><button :disabled="busy || !!pending || grid.length >= PURCHASE_PASTE_LIMIT" @click="grid.push(...Array.from({ length: Math.min(5, PURCHASE_PASTE_LIMIT-grid.length) }, emptyRow))">增加5行</button><small>最多100行 · 已有SKU确认后更新，空白保留原值 · 向右滚动查看全部列</small></div>
        <p class="paste-help">已有SKU可只填写需更新的字段，空白保留原值；长宽高的0按空值处理，其他字段的0及0%正常更新。运费自动判断包邮：任一档运费大于0设为“否”，三档均明确为0设为“是”；空白不当作0。新SKU必填：正式SKU、克重、起订量、基准采购单价、票点；未包邮时需1件及10件总运费。含专票价、专票点、专票类型均可独立留空；专票点支持13%、13或0.13。是否有货为选填说明，可填写自定义文字，不影响报价资格。合并后统一校验，实际变更计入修改记录。</p>
        <div v-show="!pending" ref="table" class="paste-grid"><table><thead><tr><th class="row-index">行</th><th v-for="([label, field], c) in columns" :key="field" :class="{ 'quantity-column': unified && (field === 'minOrderQty' || field.endsWith('MinQty')) }"><small>{{ String.fromCharCode(65 + Math.floor(c / 26) - 1).replace('@', '') }}{{ String.fromCharCode(65 + c % 26) }}</small>{{ label }}</th><th>操作</th></tr></thead><tbody>
          <tr v-for="(row, r) in grid" :key="r"><th class="row-index">{{ r + 1 }}</th><td v-for="([label, field], c) in columns" :key="field" :class="{ invalid: errors.has(`${r}:${c}`) }"><input v-model="row[c]" :data-cell="`${r}:${c}`" :aria-label="`第${r + 1}行 ${label}`" :aria-invalid="errors.has(`${r}:${c}`)" :title="errors.get(`${r}:${c}`) || row[c]" :disabled="busy || !!pending" autocomplete="off" @input="syncPasteFreeShipping(row, columns)" @focus="selected = { row:r, col:c }" @paste="paste($event, r, c)" @keydown="move($event, r, c)"><small v-if="errors.has(`${r}:${c}`)">{{ errors.get(`${r}:${c}`) }}</small></td><td><button :disabled="busy" :aria-label="`删除第${r + 1}行`" @click="grid.splice(r,1)">删除</button></td></tr>
        </tbody></table></div>
        <p v-if="check.skipped.length" class="paste-help">同批重复 SKU 保留第一条，跳过 {{ check.skipped.length }} 条：{{ check.skippedRows.map(row => `第${row.sourceRow}行 ${row.sku}`).join("、") }}</p>
        <section v-if="pending" class="paste-preview" aria-label="采购粘贴变更预览">
          <h3>确认新增 {{ previewCounts.added }} 条、更新 {{ previewCounts.updated }} 条、无变化 {{ previewCounts.unchanged }} 条</h3>
          <p>下列已有SKU将统一更新。空白保留原值，更新计入修改记录，历史报价保持不变。</p>
          <article v-for="row in pending.preview.rows" :key="row.sku">
            <h4>第{{ row.sourceRow }}行 · {{ row.sku }} · {{ row.action === 'create' ? '新增' : row.action === 'update' ? '更新' : '无变化' }}</h4>
            <p v-for="notice in row.notices" :key="notice" class="price-notice">{{ notice }}</p>
            <table v-if="row.changes.length"><thead><tr><th>字段</th><th>原值</th><th>保存后</th></tr></thead><tbody>
              <tr v-for="change in row.changes" :key="change.field"><th>{{ change.label }}</th><td>{{ displayValue(change.before, change.field) }}</td><td>{{ displayValue(change.after, change.field) }}</td></tr>
            </tbody></table>
            <p v-else>内容相同，不重复生成修改记录。</p>
          </article>
        </section>
        <div v-if="check.issues.length" class="paste-errors"><b>{{ check.issues.length }}处需要修正</b><button v-for="(issue,i) in check.issues.slice(0,5)" :key="i" @click="focusCell(issue.row,issue.column)">第{{ issue.row + 1 }}行 {{ columns[issue.column]?.[0] }}：{{ issue.message }}</button></div>
        <p v-if="message" class="paste-message" role="status">{{ message }}</p>
        <textarea v-if="showCopyFallback" class="copy-fallback" aria-label="已保存的SKU和品类" :value="savedShareText" readonly @focus="($event.target as HTMLTextAreaElement).select()" />
        <details v-if="lastIssue" class="paste-diagnostics">
          <summary>本页最近一次校验异常或等待记录</summary>
          <p>校验异常和长时间等待会自动上报，断网时暂存，恢复后补报。不含采购内容或价格。下方时间为 UTC。</p>
          <code>{{ lastIssue }}</code>
        </details>
        <footer><span>已填写 {{ check.records.length }} 条<small>{{ savedCount ? `上次成功新增/更新 ${savedCount} 条，可复制SKU和品类。` : '预览后统一确认保存；已有SKU仅更新已填写字段。' }}</small></span><div><button v-if="checking" class="cancel-check" @click="stopCheck('取消')">取消校验</button><button v-else :disabled="busy" @click="close">{{ pending ? '返回编辑' : savedCount && !check.records.length ? '完成' : '取消' }}</button><button v-if="pending" class="primary" :disabled="busy" @click="confirmSave">{{ busy ? '正在保存…' : '确认全部保存' }}</button><button v-else class="primary" :disabled="busy || !check.canSave" @click="save">{{ busy ? '正在校验…' : `预览并保存 ${check.records.length} 条` }}</button><button class="copy-saved" :disabled="busy || copying || !savedShareText" @click="copySaved">{{ copying ? '正在复制…' : '一键复制SKU和品类' }}</button></div></footer>
        <div v-if="busy" class="paste-progress" role="progressbar" :aria-label="checking ? '正在校验采购数据' : '正在保存采购数据'"><span /></div>
        <div v-if="confirmClose" class="paste-close-confirm" role="alert"><span>关闭后将丢弃尚未保存的粘贴数据。</span><button @click="confirmClose=false">继续编辑</button><button @click="emit('close')">丢弃并关闭</button></div>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.paste-dialog .cancel-check{color:#195387;border-color:#89b6df;background:#f3f9ff}
.paste-diagnostics{margin:0 24px 6px;font-size:12px;color:#436487;max-height:102px;overflow:auto;flex-shrink:0}
.paste-diagnostics summary{cursor:pointer;padding:4px 0}
.paste-diagnostics code{display:block;user-select:all;overflow-wrap:anywhere;background:#f3f6fa;padding:6px}
.paste-dialog:has(.paste-diagnostics){overflow-y:auto}

.paste-template-link{margin:0 20px 8px;align-self:flex-start;color:#176247;font-size:12px;font-weight:700;text-decoration:none;padding:7px 12px;border:1px solid #c6ddce;border-radius:6px;background:#f1f8f3}
.paste-grid th.quantity-column{background:#deedd8;color:#284a28}

.paste-preview{overflow:auto;min-height:180px;padding:0 24px 16px;flex:1}.paste-preview h3{font-size:17px}.paste-preview h4{margin:18px 0 8px}.paste-preview table{width:100%;table-layout:fixed;border-collapse:collapse;font-size:13px}.paste-preview th,.paste-preview td{border:1px solid #dde6ee;padding:8px;text-align:left;white-space:pre-wrap;overflow-wrap:anywhere}.paste-preview th{background:#f1f5f9}.paste-preview .price-notice{padding:10px;background:#fff5df;color:#805000;margin-bottom:8px}

.paste-dialog .copy-saved{background:#eef1f4;border-color:#d4dbe2;color:#45586b}.copy-fallback{margin:0 24px 12px;min-height:70px}.paste-dialog footer div{flex-wrap:wrap}
.paste-overlay{position:fixed;inset:0;z-index:1100;background:#14253f80;display:flex;align-items:center;justify-content:center;padding:24px;color:#19334c}.paste-dialog{background:white;border-radius:14px;width:min(1500px,96vw);max-height:94vh;display:flex;flex-direction:column;overflow:hidden;box-shadow:0 20px 80px #10203833}.paste-dialog header{padding:22px 26px;display:flex;justify-content:space-between;border-bottom:1px solid #dde6ee}.paste-dialog h2{margin:0 0 8px}.paste-dialog p{font-size:13px;margin:0;color:#668097}.paste-dialog button{padding:9px 14px;border:1px solid #cbd9e5;border-radius:6px;background:white;color:#31526c;cursor:pointer}.paste-dialog button:disabled{opacity:.5;cursor:not-allowed}.paste-tools{display:flex;align-items:center;gap:16px;padding:14px 24px;font-size:13px}.paste-tools small{color:#71859a}.paste-dialog .paste-help{padding:0 24px 14px;line-height:1.7}.paste-grid{overflow:auto;margin:0 24px;min-height:200px;flex:1;border:1px solid #cedbe6}.paste-grid table{border-collapse:separate;border-spacing:0;font-size:12px}.paste-grid th,.paste-grid td{border-right:1px solid #dde6ee;border-bottom:1px solid #dde6ee;min-width:160px;vertical-align:top}.paste-grid th{background:#f1f5f9;text-align:left;padding:9px;position:sticky;top:0;z-index:2;white-space:nowrap}.paste-grid th small{display:block;color:#8b9cac;margin-bottom:5px}.paste-grid .row-index{min-width:42px;width:42px;position:sticky;left:0;z-index:1}.paste-grid thead .row-index{z-index:3}.paste-grid input{border:2px solid transparent;background:transparent;box-sizing:border-box;padding:12px 8px;width:100%;min-width:160px;font:inherit;color:#19334c;border-radius:0}.paste-grid input:focus{outline:none;border-color:#2677f0;background:#eef6ff}.paste-grid td.invalid{background:#fff1ef}.paste-grid td>small{display:block;color:#c13627;max-width:190px;padding:0 8px 8px}.paste-grid td>button{margin:5px}.paste-errors{padding:10px 24px;background:#fff5ee;font-size:12px;max-height:95px;overflow:auto}.paste-errors b{margin-right:14px;color:#ae3a22}.paste-errors button{border:0;background:none;color:#b44225;padding:4px 8px}.paste-dialog .paste-message{padding:10px 24px;color:#245a87}.paste-dialog footer{display:flex;align-items:center;justify-content:space-between;padding:18px 24px;border-top:1px solid #dde6ee;font-size:14px}.paste-dialog footer small{display:block;font-size:12px;color:#7890a3;margin-top:6px}.paste-dialog footer div{display:flex;gap:10px}.paste-dialog .primary{background:#ed861c;color:#fff;border-color:#ed861c}.paste-close-confirm{padding:16px 24px;background:#fff4e1;display:flex;align-items:center;gap:12px}.paste-progress{height:4px;background:#ffead2;overflow:hidden}.paste-progress span{display:block;height:100%;width:35%;background:#ec871c;animation:progress 1.2s ease-in-out infinite}@keyframes progress{from{transform:translateX(-100%)}to{transform:translateX(400%)}}@media(max-width:700px){.paste-overlay{padding:8px}.paste-dialog footer{gap:10px;flex-wrap:wrap}.paste-tools{flex-wrap:wrap}}
</style>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { publicationTime } from '@/data/logisticsRealPriceHistory'
import type { BatchExportData } from '@/data/logisticsBatchExport'
import { batchDetails, type DetailKind } from '@/data/logisticsBatchDetails'

const props = defineProps<{ data: BatchExportData }>()
const details = computed(() => batchDetails(props.data.rows))
const selected = ref(''), search = ref(''), upload = ref('')
const scope = ref<DetailKind | 'all'>('changed')
const page = ref(1), pageSize = 30
const table = ref<HTMLElement>()
const uploads = computed(() => [...new Set(details.value.map(d => d.row.version.importBatchId).filter((id): id is string => !!id))])
const source = computed(() => upload.value ? details.value.filter(d => d.row.version.importBatchId === upload.value) : details.value)
const channels = computed(() => {
  const map = new Map<string, { id: string; name: string; provider: string; changes: number; versions: Set<number> }>()
  for (const { row, kind } of source.value) {
    const { id, name, provider } = row.channel
    const entry = map.get(id) || { id, name, provider, changes: 0, versions: new Set<number>() }
    if (kind === 'changed') entry.changes++
    entry.versions.add(row.version.number)
    map.set(id, entry)
  }
  return [...map.values()].sort((a,b) => b.changes - a.changes || a.name.localeCompare(b.name, 'zh-CN'))
})
const matched = computed(() => {
  const terms = search.value.trim().toLowerCase().split(/\s+/).filter(Boolean)
  return source.value.filter(({ row, changes }) => (!selected.value || selected.value === row.channel.id) &&
    terms.every(t => [row.country, row.channel.provider, row.channel.name, row.region, row.origin, row.version.fileName,
      row.version.importBatchId, row.after?.countryCode || row.before?.countryCode, ...changes.map(c => c.label)].join(' ').toLowerCase().includes(t)))
})
const count = (kind: DetailKind) => matched.value.filter(d => d.kind === kind).length
const tabs = computed(() => [
  { key: 'changed', name: '有变动', n: count('changed') }, { key: 'review', name: '待核对', n: count('review') },
  { key: 'same', name: '不变', n: count('same') }, { key: 'all', name: '全部', n: matched.value.length },
] as const)
const filtered = computed(() => matched.value.filter(d => scope.value === 'all' || d.kind === scope.value))
const pages = computed(() => Math.max(1, Math.ceil(filtered.value.length / pageSize)))
const rows = computed(() => filtered.value.slice((page.value-1)*pageSize, page.value*pageSize))
watch(upload, () => { selected.value = '' })
watch([scope, matched], () => { page.value = 1 })
watch(rows, () => { if (table.value) table.value.scrollTop = 0 })
</script>
<template>
  <div class="detail-summary">
    <b>{{ publicationTime(data.batch.windowStartAt || data.batch.startedAt) }}</b>
    <span>{{ data.batch.operator || (data.batch.id.startsWith('release:') ? '同批修正' : '独立发布') }} · {{ channels.length }} 个渠道</span>
    <span>全部重量段 · 不受试算重量影响</span>
    <span v-if="data.batch.id.startsWith('release:')">批次 {{ data.batch.id.slice(8,16) }}</span>
    <select v-if="uploads.length > 1" v-model="upload" aria-label="按原始上传批次筛选">
      <option value="">全部上传批次（{{ uploads.length }}）</option>
      <option v-for="id in uploads" :key="id" :value="id">{{ id.slice(0,8) }} · {{ data.batch.batches.find(b => b.importBatchId === id)?.files.join('、') }}</option>
    </select>
  </div>
  <div class="detail-layout">
    <aside aria-label="本批更新渠道">
      <button :aria-pressed="!selected" @click="selected = ''">全部渠道 <strong>{{ source.filter(d => d.kind === 'changed').length }}</strong></button>
      <button v-for="c in channels" :key="c.id" :aria-pressed="selected === c.id" @click="selected = c.id">
        <span>{{ c.name }}</span><strong>{{ c.changes }}</strong><small>{{ c.provider }} · {{ [...c.versions].map(n => 'V'+n).join('、') }}</small>
      </button>
      <p>数字为该渠道变动的重量段数</p>
    </aside>
    <section>
      <div class="filters">
        <button v-for="t in tabs" :key="t.key" :aria-pressed="scope === t.key" @click="scope = t.key">{{ t.name }} {{ t.n }}</button>
        <input v-model="search" type="text" aria-label="搜索批次详情" placeholder="搜索国家、渠道、起重等" />
      </div>
      <div ref="table" class="detail-scroll">
        <table>
          <thead><tr><th>国家 / 渠道</th><th>重量段（g）/ 费用</th><th>项目</th><th>更新前</th><th>更新后</th></tr></thead>
          <tbody v-for="({ row: r, changes, kind }, index) in rows" :key="[r.version.id,r.country,r.region,r.weight,index].join('|')">
            <tr v-for="(change, i) in changes" :key="change.label">
              <td v-if="!i" :rowspan="changes.length">
                <b>{{ r.country }}</b><span v-if="r.region !== '全国统一'">{{ r.region }}</span>
                <small>{{ r.channel.name }}{{ r.origin ? ' · ' + r.origin : '' }}</small>
                <small v-if="uploads.length > 1">批次 {{ r.version.importBatchId?.slice(0,8) }}</small>
                <details><summary>{{ r.baseline ? 'V'+r.baseline.number + ' → ' : '' }}V{{ r.version.number }} · 来源</summary>
                  <small>{{ publicationTime(r.version.publishedAt) }} · {{ r.channel.provider }}</small>
                  <small v-if="r.baseline">原表 {{ r.baseline.fileName || '未记录' }} {{ r.before?.sourceSheet || '' }} {{ r.before?.sourceRow ? '第'+r.before.sourceRow+'行' : '' }}</small>
                  <small>新表 {{ r.version.fileName || '未记录' }} {{ r.after?.sourceSheet || '' }} {{ r.after?.sourceRow ? '第'+r.after.sourceRow+'行' : '' }}</small>
                  <small>{{ r.version.importBatchId ? '上传批次 ' + r.version.importBatchId : '发布版本 ' + r.version.id }}</small>
                </details>
              </td>
              <td v-if="!i" :rowspan="changes.length">
                <template v-if="changes[0]?.label === '重量区间' && r.before && r.after">
                  {{ r.before.weightFromKg !== r.after.weightFromKg ? '下限调整' : r.before.weightToKg !== r.after.weightToKg ? '上限调整' : '边界调整' }}
                </template>
                <template v-else>{{ r.weight }}</template>
                <small v-if="r.after && r.before && r.before.pricePerKg === r.after.pricePerKg && r.after.pricePerKg != null && r.after.pricingModel !== 'per-piece-500g' && r.after.currency === r.before.currency">
                  {{ r.after.pricePerKg }} {{ !r.after.currency || r.after.currency === 'CNY' ? '元' : r.after.currency }}/kg
                  <template v-if="r.before.registrationFee === r.after.registrationFee && r.after.registrationFee"> · {{ r.after.registrationFee }} {{ !r.after.currency || r.after.currency === 'CNY' ? '元' : r.after.currency }}/票</template>
                </small>
                <small v-if="kind === 'review'">{{ r.note }}</small></td>
              <td><span :class="kind">{{ change.label }}</span></td>
              <td>{{ change.before }}</td><td><b>{{ change.after }}</b></td>
            </tr>
          </tbody>
        </table>
        <p v-if="!rows.length" role="status">当前条件下没有对应记录。<button v-if="matched.length" @click="scope = 'all'">查看全部 {{ matched.length }} 条</button></p>
      </div>
      <nav><span>共 {{ filtered.length }} 条 · 方括号含边界，圆括号不含边界</span>
        <button :disabled="page === 1" @click="page--">上一页</button>{{ page }} / {{ pages }}<button :disabled="page === pages" @click="page++">下一页</button>
      </nav>
    </section>
  </div>
</template>
<style scoped>
.detail-summary,.filters,nav{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.detail-summary{padding:11px 20px;border-bottom:1px solid #dfE7f0;color:#526880;font-size:13px}
.detail-summary b{font-size:16px;color:#203e58}.detail-summary select{max-width:330px;margin-left:auto}
.detail-layout{display:grid;grid-template-columns:245px minmax(0,1fr);height:min(63vh,660px);font-size:13px}
aside{overflow:auto;background:#f5f8fc;border-right:1px solid #dfe7f0;padding:13px}
.detail-layout button,input,select{font:inherit;color:#32516b;background:white;border:1px solid #d2dfed;border-radius:6px;padding:7px 11px;cursor:pointer}
.detail-layout button:hover{border-color:#80a7da}.detail-layout button[aria-pressed=true]{background:#2169c4;color:white;border-color:#2169c4}
aside button{display:grid;grid-template-columns:1fr auto;text-align:left;width:100%;margin-bottom:8px;align-items:center;gap:4px;overflow-wrap:anywhere}
.detail-layout aside button[aria-pressed=true]{background:#e9f3ff;color:#164d93}
aside strong{font-size:16px}aside small{grid-column:1/-1}
section{min-width:0;min-height:0;display:flex;flex-direction:column;padding:14px 18px 8px}
input{min-width:130px;flex:1;cursor:text}.detail-scroll{flex:1;overflow:auto;border:1px solid #dfe7f0;border-radius:6px;margin:12px 0 7px}
table{width:100%;min-width:660px;table-layout:fixed;border-spacing:0;text-align:left;font-variant-numeric:tabular-nums}
th,td{padding:9px 12px;overflow-wrap:anywhere}th{position:sticky;top:0;background:#eef4fa;color:#44607b;font-weight:500;z-index:1}
td{border-top:1px solid #edf2f7}tbody:hover{background:#f8fbff}th:first-child{width:25%}th:nth-child(3){width:14%}
small,p,nav{display:block;color:#607994;font-size:12px}summary{color:#2365ad;cursor:pointer;font-size:12px}
.changed,.review{color:#176455;background:#e6f6f0;display:inline-block;border-radius:4px;padding:2px 7px}
.review{background:#fff4df;color:#835b17}nav{display:flex;justify-content:end}nav span{margin-right:auto}
.detail-scroll p{text-align:center;padding:30px}nav button{padding:5px 9px}
@media(max-width:850px){.detail-layout{grid-template-columns:100%;grid-template-rows:auto minmax(0,1fr)}aside{display:flex;gap:6px;padding:8px}aside button{flex:none;width:175px;margin:0}aside p{display:none}section{padding:8px}.filters{gap:4px}.filters button{padding:4px}}
</style>

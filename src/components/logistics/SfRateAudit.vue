<script setup lang="ts">
import { computed, shallowRef, ref, watch } from 'vue'
import { logisticsRebuild, weightLabel, type Batch, type Version } from '@/data/logisticsRebuild'
import { batchRateNotices, versionRateNotices, type RateNotice } from '@/data/sfRateAudit'

const props = defineProps<{ batch?: Batch; version?: Version }>()
const fetched = shallowRef<RateNotice[]>([])
const loading = ref(false)
const failed = ref<string[]>([])
const retry = ref(0)
const notices = computed(() => props.version ? versionRateNotices(props.version) : fetched.value)
const warnings = computed(() => notices.value.filter(item => item.warning))
const changes = computed(() => notices.value.filter(item => item.before))

watch([() => props.batch, retry], async ([batch], _, cleanup) => {
  let stale = false
  cleanup(() => { stale = true })
  fetched.value = []
  failed.value = []
  loading.value = false
  if (!batch || batch.status !== 'completed') return
  const reports = batch.payload.fileReports || []
  for (const result of batch.payload.results) {
    if (result.providerName !== '顺丰' || !result.versionId || !result.channelId || result.errors) continue
    const report = reports[result.sourceFileIndex ?? 0]
    const checks = report?.sfRateChecks?.find(item => item.channelName === result.channelName)?.rows
    if (!checks && (!report?.parserVersion || result.status === 'unchanged')) continue
    loading.value = true
    try {
      const version = await logisticsRebuild.version(result.versionId)
      if (stale) return
      fetched.value = [...fetched.value, ...batchRateNotices(result, version, checks || [])]
    } catch {
      if (stale) return
      failed.value.push(result.channelName)
    }
  }
  loading.value = false
}, { immediate: true })
</script>

<template>
  <section v-if="loading || failed.length || notices.length" class="sf-audit" aria-label="顺丰原表核对">
    <p v-if="loading" role="status">正在核对顺丰公布价和折后价…</p>
    <p v-if="failed.length" class="missing">未完成原表核对 · {{ failed.join('、') }} <button type="button" @click="retry++">重新核对</button></p>
    <details v-if="warnings.length" class="discrepancy" open>
      <summary>折扣待核对 · {{ warnings.length }} 档</summary>
      <p>请核对原表和约定折扣。此提示不会自动修改计费价。</p>
      <div class="entries">
        <div v-for="(item, index) in warnings" :key="index">
          <b>{{ item.row.areaName }} {{ item.row.zoneName }} · {{ weightLabel(item.row) }}</b>
          <span>{{ item.warning }}</span>
          <small>{{ item.channel && item.channel !== item.row.sourceSheet ? item.channel + ' · ' : '' }}{{ item.row.sourceSheet }} {{ item.row.sourceSettlementRateCell }}</small>
        </div>
      </div>
    </details>
    <details v-if="changes.length" class="catalog" open>
      <summary>公布价变化，计费公斤价未变 · {{ changes.length }} 档</summary>
      <div class="entries">
        <div v-for="(item, index) in changes" :key="index">
          <b>{{ item.row.areaName }} {{ item.row.zoneName }} · {{ weightLabel(item.row) }}</b>
          <span>公布价 {{ item.before }} → {{ item.row.sourceOriginalRate }} 元/kg · 计费价 {{ item.row.pricePerKg }} 元/kg</span>
          <small>{{ item.channel && item.channel !== item.row.sourceSheet ? item.channel + ' · ' : '' }}{{ item.row.sourceSheet }} {{ item.row.sourceOriginalRateCell }}</small>
        </div>
      </div>
    </details>
  </section>
</template>

<style scoped>
.sf-audit { display:grid; gap:8px; margin:12px 16px; min-width:0; font-size:14px; }
details,.missing { border-radius:8px; padding:12px 16px; border:1px solid; }
.discrepancy,.missing { background:#fff5f4; border-color:#ffb4ad; color:#ad241c; }
.catalog { background:#f1f7ff; border-color:#b6d2f6; color:#164f91; }
summary { cursor:pointer; font-weight:700; }
p { margin:6px 0; }
.entries { max-height:240px; overflow:auto; margin-top:8px; }
.entries > div { display:grid; grid-template-columns:minmax(185px,1fr) 2fr minmax(150px,1fr); gap:6px 14px; padding:8px 0; border-top:1px solid #233f5d18; align-items:baseline; overflow-wrap:anywhere; }
.entries small { color:#445973; font-size:13px; }
@media(max-width:960px) { .entries > div { grid-template-columns:1fr; } }
</style>

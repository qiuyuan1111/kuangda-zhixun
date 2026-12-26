<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  actions, configureAgent, modelChoices, readAgentModels,
  type Control, type ModelCatalog, type Switches,
} from '../agent'

const props = defineProps<{ current: Control; catalog: ModelCatalog }>()
const emit = defineEmits<{ close: []; applied: [control: Control] }>()
const initial = props.current
const { catalog } = props
const selected = ref(initial.model || catalog.default)
const custom = ref('')
const model = computed(() => selected.value || custom.value.trim())
const visible = ref<string[] | null>(null)
const groups = computed(() => modelChoices(catalog, visible.value))
const outsideList = computed(() => !!selected.value && !groups.value.some(g => g.ids.includes(selected.value)))
const retired = computed(() => catalog.retired.includes(model.value))
const shutdownDates = new Map(Object.entries(catalog.shutdown))
const shutdown = computed(() => shutdownDates.get(model.value))
const missing = computed(() => visible.value !== null && !visible.value.includes(model.value))
const features = ref<Switches>(initial.running ? {...initial.features} : {patrol:true, diagnose:true, review:true})
const keyField = ref<HTMLInputElement>()
const loading = ref<'models' | 'start' | ''>('')
const error = ref('')
const enabledCount = computed(() => Object.values(features.value).filter(Boolean).length)
const blocked = computed(() => !!enabledCount.value && (retired.value || (!!selected.value && missing.value)))

function changedKey() {
  visible.value = null
  error.value = ''
}
function clearKey() {
  if (keyField.value) keyField.value.value = ''
  changedKey()
}
watch(enabledCount, count => { if (!count) clearKey() })
function close() {
  if (loading.value) return
  clearKey()
  emit('close')
}
function readKey() {
  const value = keyField.value?.value.trim() || undefined
  if ((value && !/^sk-[A-Za-z0-9_-]{8,2045}$/.test(value)) || (!value && !initial.hasKey)) {
    error.value = '请填写以 sk- 开头的 OpenAI API Key。'
    keyField.value?.focus()
  }
  return value
}
function showFailure(e: unknown) {
  error.value = e instanceof Error && e.message !== 'Failed to fetch' ? e.message : '本机助手连接中断，请重新打开。'
}
async function refreshModels() {
  if (loading.value || !enabledCount.value) return
  changedKey()
  const apiKey = readKey()
  if (error.value) return
  loading.value = 'models'
  try {
    visible.value = await readAgentModels(apiKey)
  } catch (e) {
    showFailure(e)
  } finally {
    loading.value = ''
  }
}
async function launch() {
  if (loading.value || blocked.value) return
  error.value = ''
  const apiKey = enabledCount.value ? readKey() : undefined
  if (error.value) return
  if (enabledCount.value && (!model.value || /^sk-/i.test(model.value))) {
    error.value = '请填写模型 ID，密钥只填在 API Key 一栏。'
    return
  }
  clearKey()
  loading.value = 'start'
  try {
    const update = await configureAgent({
      provider: 'openai', features: {...features.value}, model: enabledCount.value ? model.value : '',
      ...(apiKey ? {apiKey} : {}),
    })
    emit('applied', update)
  } catch (e) {
    showFailure(e)
  } finally {
    loading.value = ''
  }
}
</script>

<template>
  <el-dialog :model-value="true" title="启动配置" width="min(554px,94vw)" align-center
    :close-on-click-modal="false" :close-on-press-escape="!loading" :show-close="!loading" @close="close">
    <form class="settings" autocomplete="off" @submit.prevent="launch">
      <fieldset v-if="enabledCount" :disabled="!!loading">
        <div class="row">
          <label for="agent-key">OpenAI API Key</label>
          <a href="https://platform.openai.com/settings/organization/billing/credit-grants"
            target="_blank" rel="noreferrer">查看赠额和有效期 ↗</a>
        </div>
        <div class="key-row">
          <input id="agent-key" ref="keyField" type="password" maxlength="2048" autocomplete="new-password"
            spellcheck="false" @input="changedKey"
            :placeholder="initial.hasKey ? '留空沿用当前会话密钥' : 'sk-…'" />
          <button type="button" class="btn read" @click="refreshModels">
            {{ loading === 'models' ? '正在读取…' : visible ? '重新读取' : '读取可用模型' }}
          </button>
        </div>
        <p class="tip" role="status" v-if="visible">当前 Key 可见 {{ visible.length }} 个 GPT 候选。启动时会验证函数调用权限。</p>
        <p class="tip" v-else>密钥仅在本机会话内使用。读取列表不会调用模型。</p>
        <div class="row model">
          <label for="agent-model">模型名称</label>
          <a href="https://platform.openai.com/settings/organization/limits"
            target="_blank" rel="noreferrer">模型与限额 ↗</a>
        </div>
        <select id="agent-model" v-model="selected" @change="error=''">
          <option v-if="outsideList" :value="selected">{{ selected }} · {{ missing ? '未列出' : '当前配置' }}</option>
          <optgroup v-for="group in groups" :key="group.label" :label="group.label">
            <option v-for="id in group.ids" :key="id" :value="id">
              {{ id }}{{ catalog.presets[id] ? ' · ' + catalog.presets[id] : '' }}
            </option>
          </optgroup>
          <option value="">手动输入其他模型 ID…</option>
        </select>
        <input v-if="!selected" v-model="custom" class="custom" aria-label="自定义模型 ID"
          maxlength="120" autocomplete="off" spellcheck="false" placeholder="输入支持函数调用的模型 ID" @input="error=''">
        <p class="tip warn" v-if="retired" role="alert">该模型已停用，请重新选择。</p>
        <p class="tip warn" v-else-if="missing && selected" role="alert">当前 Key 未列出所选模型。请换一个，或手动输入已获授权的 ID。</p>
        <p class="tip warn" v-else-if="shutdown">该模型将于 {{shutdown}} 停用，建议更换。
          <a href="https://developers.openai.com/api/docs/deprecations" target="_blank" rel="noreferrer">查看公告 ↗</a>
        </p>
        <p class="tip" v-else-if="!selected || !catalog.presets[selected]">请确认模型支持 Responses API 和函数调用。</p>
        <p class="tip" v-else>API 赠额按密钥所属组织抵扣，无需开启数据共享。</p>
      </fieldset>
      <p class="tip" v-else>三项都已关闭。无需密钥，将使用本机规则和视觉检测。</p>
      <fieldset :disabled="!!loading">
        <legend>按功能启用 AI <small>{{ enabledCount }} / 3</small></legend>
        <label v-for="item in actions" :key="item.id" class="option">
          <span><b>{{item.label}}</b><small>{{item.hint}}</small></span>
          <input type="checkbox" role="switch" :aria-label="item.label" v-model="features[item.id]">
        </label>
      </fieldset>
      <p class="tip" v-if="enabledCount">启动验证可能产生一次费用。只发送汇总数字，录像和局部图留在本机。</p>
      <p class="tip" v-else>录像和局部图留在本机，纠错由管理员确认。</p>
      <div v-if="error" class="failure" role="alert">{{error}}</div>
      <div class="controls">
        <button type="button" class="btn" :disabled="!!loading" @click="close">取消</button>
        <button type="submit" class="btn primary" :disabled="!!loading || blocked">
          {{ loading === 'start' ? '正在验证连接…' : initial.running ? '应用配置' : '确认启动' }}
        </button>
      </div>
    </form>
  </el-dialog>
</template>

<style scoped>
.settings{display:grid;grid-template-columns:minmax(0,1fr);gap:16px;color:var(--ink);max-height:calc(100dvh - 132px);overflow:auto;padding:3px 6px}
fieldset{border:0;padding:0;margin:0;min-width:0}
legend,.row label{font-size:14px;font-weight:600}
legend{padding:0 0 8px}
legend small{font-weight:500;color:var(--teal);margin-left:6px}
.row,.key-row{display:flex;align-items:center;justify-content:space-between;gap:8px}
.row{margin-bottom:7px;flex-wrap:wrap}
.row.model{margin-top:16px}
a{color:var(--teal);font-size:13px;text-decoration:none}
a:hover{text-decoration:underline}
.key-row .read{white-space:nowrap;color:var(--teal);font-size:13px;padding:10px 12px}
.key-row input,.custom,select{box-sizing:border-box;border:1px solid var(--line);border-radius:9px;padding:10px 12px;width:100%;min-width:0;background:white;font:inherit;color:inherit}
select{cursor:pointer;text-overflow:ellipsis}
.custom{margin-top:8px}
input:focus-visible,select:focus-visible{outline:2px solid var(--teal);outline-offset:2px}
.tip,.option small{margin:0;color:var(--muted);font-size:13px;line-height:1.55}
fieldset .tip{margin-top:6px}
.warn{color:#a3440e}
.option{display:flex;align-items:center;justify-content:space-between;gap:12px;border-top:1px solid var(--line);padding:10px 0;cursor:pointer}
.option small{display:block;margin-top:2px}
.option input{appearance:none;flex:none;border:0;border-radius:24px;background:#a8b6b5;width:42px;height:24px;padding:3px;cursor:pointer}
.option input::after{content:'';display:block;width:18px;height:18px;border-radius:50%;background:white;transition:transform .15s}
.option input:checked{background:var(--teal)}
.option input:checked::after{transform:translateX(18px)}
.controls{display:flex;gap:10px;justify-content:flex-end}
.failure{background:#fff2e9;color:#9a390b;padding:10px 12px;border-radius:8px}
</style>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { actions, configureAgent, type Control, type Startup, type Switches } from '../agent'

const props = defineProps<{ current: Control }>()
const emit = defineEmits<{ close: []; applied: [control: Control] }>()
const initial = props.current
const provider = ref<Startup['provider']>(initial.provider === 'ollama' ? 'ollama' : 'openai')
const model = ref(initial.provider === 'rules' ? 'gpt-4.1-mini' : initial.model)
const features = ref<Switches>(initial.running ? {...initial.features} : {patrol:true, diagnose:true, review:true})
const keyField = ref<HTMLInputElement>()
const loading = ref(false)
const error = ref('')
const enabledCount = computed(() => Object.values(features.value).filter(Boolean).length)
const external = computed(() => enabledCount.value > 0 && provider.value === 'openai')
const reuse = computed(() => external.value && initial.hasKey)
function clearKey() {
  if (keyField.value) keyField.value.value = ''
}
function selectProvider(next: Startup['provider']) {
  if (provider.value === next) return
  clearKey()
  error.value = ''
  provider.value = next
  model.value = initial.provider === next ? initial.model : next === 'ollama' ? 'qwen2.5:3b' : 'gpt-4.1-mini'
}
function close() {
  if (loading.value) return
  clearKey()
  emit('close')
}
async function launch() {
  if (loading.value) return
  error.value = ''
  const apiKey = external.value ? keyField.value?.value.trim() : undefined
  if (external.value && !apiKey && !reuse.value) {
    error.value = '请填写 OpenAI API Key。'
    keyField.value?.focus()
    return
  }
  if (enabledCount.value && !model.value.trim()) {
    error.value = '请填写模型名称。'
    return
  }
  clearKey()
  loading.value = true
  try {
    const update = await configureAgent({
      provider: provider.value, features: {...features.value}, model: model.value.trim(),
      ...(apiKey ? {apiKey} : {}),
    })
    emit('applied', update)
  } catch (e) {
    error.value = e instanceof Error && e.message !== 'Failed to fetch' ? e.message : '本机助手连接中断，请重新打开。'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <el-dialog :model-value="true" title="启动配置" width="min(540px,94vw)" align-center
    :close-on-click-modal="false" :close-on-press-escape="!loading" :show-close="!loading" @close="close">
    <form class="settings" autocomplete="off" @submit.prevent="launch">
      <fieldset :disabled="loading">
        <legend>AI 服务</legend>
        <div class="providers">
          <button type="button" :aria-pressed="provider==='openai'" @click="selectProvider('openai')">OpenAI API</button>
          <button type="button" :aria-pressed="provider==='ollama'" @click="selectProvider('ollama')">本机 Ollama</button>
        </div>
        <label v-if="enabledCount" class="field">模型名称
          <input v-model="model" maxlength="120" spellcheck="false" placeholder="输入可用的模型名称">
        </label>
        <label v-if="external" class="field">OpenAI API Key
          <input ref="keyField" type="password" maxlength="2048" autocomplete="new-password" spellcheck="false"
            :placeholder="reuse ? '当前会话已配置，留空沿用原密钥' : 'sk-…'" />
        </label>
        <p class="tip" v-if="external">密钥仅用于本机当前会话，停止后清除。连接验证可能产生一次 API 费用。</p>
        <p class="tip" v-else-if="enabledCount">使用本机 Ollama 服务，启动前请确认所填模型已安装。</p>
        <p class="tip" v-else>三项都已关闭。无需密钥，将使用本机规则和视觉检测。</p>
      </fieldset>
      <fieldset :disabled="loading">
        <legend>按功能启用 AI <small>{{ enabledCount }} / 3</small></legend>
        <label v-for="item in actions" :key="item.id" class="option">
          <span><b>{{item.label}}</b><small>{{item.hint}}</small></span>
          <input type="checkbox" role="switch" :aria-label="item.label" v-model="features[item.id]">
        </label>
      </fieldset>
      <p class="tip">只向模型发送汇总数字。录像和局部图留在本机，纠错始终由管理员确认。</p>
      <div v-if="error" class="failure" role="alert">{{error}}</div>
      <div class="controls">
        <button type="button" class="btn" :disabled="loading" @click="close">取消</button>
        <button type="submit" class="btn primary" :disabled="loading">
          {{ loading ? '正在验证连接…' : initial.running ? '应用配置' : '确认启动' }}
        </button>
      </div>
    </form>
  </el-dialog>
</template>

<style scoped>
.settings{display:grid;gap:18px;color:var(--ink);max-height:calc(100dvh - 140px);overflow:auto;padding:2px 6px}
fieldset{border:0;padding:0;margin:0;min-width:0}
legend,.field{font-size:14px;font-weight:600}
legend{padding:0 0 8px}
legend small{font-weight:500;color:var(--teal);margin-left:6px}
.providers{display:flex;background:#f1f5f4;border-radius:10px;padding:4px;gap:4px}
.providers button{background:transparent;padding:9px;flex:1;border-radius:7px;color:var(--muted)}
.providers button[aria-pressed=true]{background:white;color:var(--teal);box-shadow:0 1px 4px #0a483819;font-weight:650}
.field{display:grid;gap:7px;margin:12px 0 0}
.field input{border:1px solid var(--line);border-radius:9px;padding:10px 12px;width:100%;font-weight:400;min-width:0}
.field input:focus-visible,.option input:focus-visible{outline:2px solid var(--teal);outline-offset:2px}
.tip,.option small{color:var(--muted);font-size:13px;line-height:1.55}
fieldset .tip{margin:8px 0 0}
.option{display:flex;align-items:center;justify-content:space-between;gap:12px;border-top:1px solid var(--line);padding:11px 0;cursor:pointer}
.option small{display:block;margin-top:2px}
.option input{appearance:none;flex:none;border:0;border-radius:24px;background:#a8b6b5;width:42px;height:24px;padding:3px;cursor:pointer}
.option input::after{content:'';display:block;width:18px;height:18px;border-radius:50%;background:white;transition:transform .15s}
.option input:checked{background:var(--teal)}
.option input:checked::after{transform:translateX(18px)}
.controls{display:flex;gap:10px;justify-content:flex-end}
.failure{background:#fff2e9;color:#9a390b;padding:10px 12px;border-radius:8px}
</style>

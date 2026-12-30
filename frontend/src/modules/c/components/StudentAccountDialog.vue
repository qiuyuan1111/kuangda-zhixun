<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import StudentAvatar from './StudentAvatar.vue'
import {
  AVATAR_PRESETS,
  DEFAULT_AVATAR,
  avatarPreset,
  useStudentStore,
} from '../stores/student'

type AuthMode = 'register' | 'login' | 'edit'

const props = defineProps<{
  modelValue: boolean
  mode: AuthMode
}>()
const emit = defineEmits<{ (event: 'update:modelValue', value: boolean): void }>()

const studentStore = useStudentStore()
const activeMode = ref<AuthMode>(props.mode)
const busy = ref(false)
const error = ref('')
const fileInput = ref<HTMLInputElement | null>(null)
const form = reactive({
  studentNo: '',
  name: '',
  password: '',
  confirmPassword: '',
  avatar: DEFAULT_AVATAR,
})

function resetForm(mode: AuthMode) {
  error.value = ''
  busy.value = false
  if (mode === 'edit' && studentStore.currentStudent) {
    form.name = studentStore.currentStudent.name
    form.avatar = studentStore.currentStudent.avatar || DEFAULT_AVATAR
  } else {
    form.studentNo = ''
    form.name = ''
    form.password = ''
    form.confirmPassword = ''
    form.avatar = DEFAULT_AVATAR
  }
}

watch(
  () => [props.modelValue, props.mode] as const,
  ([open, mode]) => {
    if (!open) return
    activeMode.value = mode
    resetForm(mode)
  },
  { immediate: true },
)

function close() {
  emit('update:modelValue', false)
}

function switchMode(mode: AuthMode) {
  activeMode.value = mode
  resetForm(mode)
}

function choosePreset(id: string) {
  form.avatar = id
  error.value = ''
}

function pickFile() {
  fileInput.value?.click()
}

function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!/^image\/(png|jpe?g|webp|gif)$/i.test(file.type)) {
    error.value = '请选择 PNG、JPG、WEBP 或 GIF 图片'
    return
  }
  if (file.size > 1024 * 1024) {
    error.value = '头像图片不能超过 1MB'
    return
  }
  const reader = new FileReader()
  reader.onload = () => {
    const dataUrl = typeof reader.result === 'string' ? reader.result : ''
    if (!dataUrl.startsWith('data:image/')) {
      error.value = '头像图片读取失败，请重试'
      return
    }
    form.avatar = dataUrl
    error.value = ''
  }
  reader.onerror = () => {
    error.value = '头像图片读取失败，请重试'
  }
  reader.readAsDataURL(file)
}

async function submit() {
  if (busy.value) return
  error.value = ''
  busy.value = true
  try {
    if (activeMode.value === 'register') {
      await studentStore.register({
        studentNo: form.studentNo,
        name: form.name,
        password: form.password,
        confirmPassword: form.confirmPassword,
        avatar: form.avatar,
      })
      ElMessage.success('注册成功，已使用你选择的头像')
      close()
    } else if (activeMode.value === 'login') {
      await studentStore.login(form.studentNo, form.password)
      ElMessage.success('登录成功')
      close()
    } else {
      await studentStore.updateProfile({ name: form.name, avatar: form.avatar })
      ElMessage.success('资料已更新')
      close()
    }
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '操作失败，请稍后重试'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    width="480px"
    :close-on-click-modal="!busy"
    :show-close="!busy"
    class="student-account-dialog"
    @update:model-value="(value: boolean) => emit('update:modelValue', value)"
  >
    <template #header>
      <div class="dialog-title">
        <span>{{ activeMode === 'register' ? '学生注册' : activeMode === 'login' ? '学生登录' : '修改个人资料' }}</span>
        <span class="title-sub">矿大寻座 · 学生账号</span>
      </div>
    </template>

    <div v-if="activeMode !== 'edit'" class="mode-tabs" role="tablist">
      <button
        type="button"
        role="tab"
        :aria-selected="activeMode === 'register'"
        :class="{ selected: activeMode === 'register' }"
        @click="switchMode('register')"
      >
        注册
      </button>
      <button
        type="button"
        role="tab"
        :aria-selected="activeMode === 'login'"
        :class="{ selected: activeMode === 'login' }"
        @click="switchMode('login')"
      >
        登录
      </button>
    </div>

    <form class="account-form" @submit.prevent="submit">
      <div v-if="activeMode !== 'edit'" class="field">
        <label for="student-no">学号 / 账号</label>
        <input
          id="student-no"
          v-model="form.studentNo"
          type="text"
          autocomplete="username"
          maxlength="20"
          placeholder="例如 20261234"
        />
      </div>

      <div v-if="activeMode !== 'login'" class="field">
        <label for="student-name">姓名</label>
        <input
          id="student-name"
          v-model="form.name"
          type="text"
          autocomplete="name"
          maxlength="20"
          placeholder="请输入显示姓名"
        />
      </div>

      <div v-if="activeMode !== 'edit'" class="field">
        <label for="student-password">密码</label>
        <input
          id="student-password"
          v-model="form.password"
          type="password"
          :autocomplete="activeMode === 'register' ? 'new-password' : 'current-password'"
          maxlength="32"
          placeholder="6-32 位密码"
        />
      </div>

      <div v-if="activeMode === 'register'" class="field">
        <label for="student-confirm">确认密码</label>
        <input
          id="student-confirm"
          v-model="form.confirmPassword"
          type="password"
          autocomplete="new-password"
          maxlength="32"
          placeholder="再次输入密码"
        />
      </div>

      <div v-if="activeMode !== 'login'" class="field avatar-field">
        <label>头像</label>
        <div class="avatar-picker">
          <div class="avatar-preview">
            <StudentAvatar :avatar="form.avatar" :name="form.name" :size="62" />
            <span>{{ avatarPreset(form.avatar)?.label ?? '自定义头像' }}</span>
          </div>
          <div class="preset-grid" aria-label="选择预设头像">
            <button
              v-for="preset in AVATAR_PRESETS"
              :key="preset.id"
              type="button"
              class="preset-button"
              :class="{ selected: form.avatar === preset.id }"
              :title="preset.label"
              :aria-label="`选择${preset.label}头像`"
              @click="choosePreset(preset.id)"
            >
              <StudentAvatar :avatar="preset.id" :size="34" />
            </button>
            <button type="button" class="upload-button" @click="pickFile">
              上传图片
            </button>
            <input
              ref="fileInput"
              class="file-input"
              type="file"
              accept="image/png,image/jpeg,image/webp,image/gif"
              @change="onFileChange"
            />
          </div>
        </div>
        <p class="hint">注册或修改时选哪个头像，对话里就显示哪个头像（图片不超过 1MB）。</p>
      </div>

      <p v-if="error" class="form-error" role="alert">{{ error }}</p>

      <div class="form-actions">
        <button type="button" class="cancel-button" :disabled="busy" @click="close">取消</button>
        <button type="submit" class="submit-button" :disabled="busy">
          {{
            busy
              ? '处理中…'
              : activeMode === 'register'
                ? '注册并登录'
                : activeMode === 'login'
                  ? '登录'
                  : '保存修改'
          }}
        </button>
      </div>
    </form>
  </el-dialog>
</template>

<style scoped>
.dialog-title { display: flex; flex-direction: column; gap: 4px; color: #163f38; font-size: 20px; font-weight: 800; }
.title-sub { color: #8b7b60; font-size: 12px; font-weight: 500; letter-spacing: .08em; }
.mode-tabs { display: flex; gap: 8px; margin-bottom: 16px; padding: 4px; border-radius: 12px; background: #f1ece1; }
.mode-tabs button { flex: 1; padding: 8px 12px; border: 0; border-radius: 9px; background: transparent; color: #6f624a; font: inherit; font-weight: 600; cursor: pointer; }
.mode-tabs button.selected { background: #fffdf8; color: #166b5c; box-shadow: 0 2px 8px rgba(90, 74, 43, .1); }
.account-form { display: flex; flex-direction: column; gap: 13px; }
.field { display: flex; flex-direction: column; gap: 6px; }
.field label { color: #4f4738; font-size: 13.5px; font-weight: 600; }
.field input[type="text"], .field input[type="password"] {
  width: 100%; box-sizing: border-box; padding: 10px 12px; border: 1px solid #d9d0bf; border-radius: 10px;
  background: #fffdf9; color: #3c3529; font: inherit; outline: none; transition: border-color .15s ease, box-shadow .15s ease;
}
.field input:focus { border-color: #1f8a76; box-shadow: 0 0 0 3px rgba(31, 138, 118, .12); }
.avatar-picker { display: flex; align-items: flex-start; gap: 14px; }
.avatar-preview { display: flex; flex-direction: column; align-items: center; gap: 5px; min-width: 74px; color: #8b7b60; font-size: 12px; }
.preset-grid { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.preset-button {
  display: grid; place-items: center; width: 42px; height: 42px; padding: 0; border: 2px solid transparent;
  border-radius: 50%; background: #f8f4ea; cursor: pointer; transition: border-color .15s ease, transform .15s ease;
}
.preset-button:hover { transform: translateY(-1px); }
.preset-button.selected { border-color: #1f8a76; background: #fff; }
.upload-button { padding: 8px 11px; border: 1px dashed #b9aa8d; border-radius: 10px; background: #fffdf8; color: #6d5c3e; font: inherit; font-size: 12.5px; cursor: pointer; }
.file-input { display: none; }
.hint { margin: 2px 0 0; color: #8b7b60; font-size: 12px; line-height: 1.6; }
.form-error { margin: 0; padding: 9px 11px; border-radius: 9px; background: #fff0ed; color: #b42318; font-size: 13px; }
.form-actions { display: flex; justify-content: flex-end; gap: 10px; margin-top: 4px; }
.cancel-button, .submit-button { padding: 9px 18px; border-radius: 10px; font: inherit; font-size: 14px; cursor: pointer; }
.cancel-button { border: 1px solid #d9d0bf; background: #fffdf9; color: #6f624a; }
.submit-button { border: 1px solid #166b5c; background: #166b5c; color: #fff; font-weight: 700; }
.cancel-button:disabled, .submit-button:disabled { cursor: not-allowed; opacity: .55; }
</style>
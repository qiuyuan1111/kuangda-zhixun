import { defineStore } from 'pinia'
import { ApiError, apiGet, apiPost, apiRequest } from '@/api/client'

export interface StudentProfile {
  id: string
  studentNo: string
  name: string
  avatar: string
  createdAt: string
}

export type StudentAccount = StudentProfile

export interface StudentRegistrationInput {
  studentNo: string
  name: string
  password: string
  confirmPassword: string
  avatar: string
}

export interface StudentProfileInput {
  name: string
  avatar: string
}

interface StudentAuthData {
  token: string
  expiresAt: string
  student: StudentProfile
}

export interface AvatarPreset {
  id: string
  emoji: string
  label: string
  background: string
}

export type StudentAuthAction = 'register' | 'login' | 'restore' | 'logout' | 'expire' | ''

export const DEFAULT_AVATAR = 'preset:book'
export const STUDENT_SESSION_HEADER = 'X-Student-Session'

export const AVATAR_PRESETS: AvatarPreset[] = [
  { id: 'preset:book', emoji: '📚', label: '书卷', background: '#e4efe9' },
  { id: 'preset:panda', emoji: '🐼', label: '熊猫', background: '#e8f0e8' },
  { id: 'preset:fox', emoji: '🦊', label: '小狐', background: '#f7ead9' },
  { id: 'preset:rabbit', emoji: '🐰', label: '白兔', background: '#f5e9ed' },
  { id: 'preset:cat', emoji: '🐱', label: '猫咪', background: '#f7f0dc' },
  { id: 'preset:penguin', emoji: '🐧', label: '企鹅', background: '#e4edf5' },
  { id: 'preset:koala', emoji: '🐨', label: '考拉', background: '#ece9e2' },
  { id: 'preset:bear', emoji: '🐻', label: '小熊', background: '#f3e6d8' },
]

const STUDENT_NO_PATTERN = /^[A-Za-z0-9_-]{4,20}$/
const MAX_AVATAR_DATA_URL_LENGTH = 1_500_000

export function avatarPreset(avatar: string | undefined | null): AvatarPreset | null {
  if (!avatar) return null
  return AVATAR_PRESETS.find((item) => item.id === avatar) ?? null
}

export function validateStudentNo(studentNo: string): string | null {
  const value = studentNo.trim()
  if (!value) return '请输入学号或账号'
  if (!STUDENT_NO_PATTERN.test(value)) return '学号需为 4-20 位字母、数字、下划线或短横线'
  return null
}

export function validateStudentName(name: string): string | null {
  const value = name.trim()
  if (!value) return '请输入姓名'
  if (value.length < 2 || value.length > 20) return '姓名长度需为 2-20 个字符'
  return null
}

export function validatePassword(password: string): string | null {
  if (!password) return '请输入密码'
  if (password.length < 6 || password.length > 32) return '密码长度需为 6-32 位'
  return null
}

export function validateAvatar(avatar: string): string | null {
  if (!avatar) return '请选择头像'
  if (avatarPreset(avatar)) return null
  if (avatar.length > MAX_AVATAR_DATA_URL_LENGTH) return '头像图片不能超过 1MB'
  if (/^data:image\/(png|jpe?g|webp|gif);base64,/i.test(avatar)) return null
  return '头像格式不支持，请选择预设头像或上传 PNG、JPG、WEBP、GIF 图片'
}

export function validateRegistration(input: StudentRegistrationInput): string | null {
  return (
    validateStudentNo(input.studentNo) ??
    validateStudentName(input.name) ??
    validatePassword(input.password) ??
    (input.password !== input.confirmPassword ? '两次输入的密码不一致' : null) ??
    validateAvatar(input.avatar)
  )
}

export function validateProfile(input: StudentProfileInput): string | null {
  return validateStudentName(input.name) ?? validateAvatar(input.avatar)
}

function sessionHeaders(token: string): Record<string, string> {
  return { [STUDENT_SESSION_HEADER]: token }
}

export const useStudentStore = defineStore('student', {
  state: () => ({
    // 令牌仅驻留内存，禁止写入 localStorage 等浏览器持久化存储。
    token: '',
    tokenExpiresAt: '',
    student: null as StudentProfile | null,
    sessionChecked: true,
    restoring: false,
    lastAuthAction: '' as StudentAuthAction,
  }),
  getters: {
    currentStudent(state): StudentProfile | null {
      return state.student
    },
    isLoggedIn(state): boolean {
      return Boolean(state.token && state.student)
    },
    hasSession(state): boolean {
      return Boolean(state.token)
    },
  },
  actions: {
    applyAuth(data: StudentAuthData, action: StudentAuthAction) {
      this.token = data.token
      this.tokenExpiresAt = data.expiresAt
      this.student = data.student
      this.sessionChecked = true
      this.lastAuthAction = action
    },
    clearSession(action: StudentAuthAction = 'logout') {
      this.token = ''
      this.tokenExpiresAt = ''
      this.student = null
      this.sessionChecked = true
      this.lastAuthAction = action
    },
    expireSession() {
      if (this.token || this.student) this.clearSession('expire')
    },
    async register(input: StudentRegistrationInput): Promise<StudentProfile> {
      const error = validateRegistration(input)
      if (error) throw new Error(error)
      const { data } = await apiPost<StudentAuthData>(
        '/api/v1/search/student/register',
        {
          studentNo: input.studentNo.trim(),
          name: input.name.trim(),
          password: input.password,
          confirmPassword: input.confirmPassword,
          avatar: input.avatar,
        },
        { role: 'STUDENT' },
      )
      this.applyAuth(data, 'register')
      return data.student
    },
    async login(studentNo: string, password: string): Promise<StudentProfile> {
      const error = validateStudentNo(studentNo) ?? validatePassword(password)
      if (error) throw new Error(error)
      const { data } = await apiPost<StudentAuthData>(
        '/api/v1/search/student/login',
        { studentNo: studentNo.trim(), password },
        { role: 'STUDENT' },
      )
      this.applyAuth(data, 'login')
      return data.student
    },
    async restore(): Promise<StudentProfile | null> {
      if (!this.token) {
        this.sessionChecked = true
        this.student = null
        return null
      }
      if (this.restoring) return this.student
      this.restoring = true
      try {
        const { data } = await apiGet<StudentProfile>('/api/v1/search/student/me', {
          role: 'STUDENT',
          headers: sessionHeaders(this.token),
        })
        this.student = data
        this.sessionChecked = true
        this.lastAuthAction = 'restore'
        return data
      } catch (cause) {
        if (cause instanceof ApiError && cause.status === 401) {
          this.expireSession()
          return null
        }
        this.sessionChecked = true
        throw cause
      } finally {
        this.restoring = false
      }
    },
    async updateProfile(input: StudentProfileInput): Promise<StudentProfile> {
      if (!this.token) throw new Error('请先注册或登录')
      const error = validateProfile(input)
      if (error) throw new Error(error)
      try {
        const { data } = await apiRequest<StudentProfile>('/api/v1/search/student/profile', {
          method: 'PATCH',
          body: { name: input.name.trim(), avatar: input.avatar },
          headers: sessionHeaders(this.token),
          role: 'STUDENT',
        })
        this.student = data
        return data
      } catch (cause) {
        if (cause instanceof ApiError && cause.status === 401) this.expireSession()
        throw cause
      }
    },
    async logout(): Promise<void> {
      const token = this.token
      this.clearSession('logout')
      if (!token) return
      try {
        await apiPost('/api/v1/search/student/logout', undefined, {
          role: 'STUDENT',
          headers: sessionHeaders(token),
        })
      } catch {
        // 退出登录以本地立即失效为准，后端会话可由过期时间兜底
      }
    },
  },
})
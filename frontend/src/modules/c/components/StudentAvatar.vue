<script setup lang="ts">
import { computed } from 'vue'
import { avatarPreset, DEFAULT_AVATAR } from '../stores/student'

const props = withDefaults(
  defineProps<{
    avatar?: string | null
    name?: string
    size?: number
  }>(),
  { avatar: '', name: '', size: 36 },
)

const preset = computed(() => avatarPreset(props.avatar || DEFAULT_AVATAR) ?? avatarPreset(DEFAULT_AVATAR))
const isImage = computed(() => /^data:image\//i.test(props.avatar ?? ''))
const imageSrc = computed(() => props.avatar ?? '')
const initial = computed(() => props.name.trim().slice(0, 1) || '学')
const style = computed(() => ({
  width: `${props.size}px`,
  height: `${props.size}px`,
  fontSize: `${Math.max(12, Math.round(props.size * 0.46))}px`,
  background: preset.value?.background ?? '#e4efe9',
}))
</script>

<template>
  <span class="student-avatar" :style="style" aria-hidden="true">
    <img v-if="isImage" :src="imageSrc" alt="" />
    <span v-else-if="preset" class="avatar-emoji">{{ preset.emoji }}</span>
    <span v-else class="avatar-initial">{{ initial }}</span>
  </span>
</template>

<style scoped>
.student-avatar {
  display: inline-grid;
  place-items: center;
  flex: none;
  overflow: hidden;
  border-radius: 50%;
  line-height: 1;
  user-select: none;
}
.student-avatar img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.avatar-emoji, .avatar-initial { display: block; }
</style>
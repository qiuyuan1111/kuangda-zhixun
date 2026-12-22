<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSessionStore, type DemoRole } from '@/stores/session'

const session = useSessionStore()
const route = useRoute()
const router = useRouter()

const navItems = computed(() =>
  session.role === 'GOVERNANCE_ADMIN'
    ? [{ to: '/admin/governance/tickets', label: '治理工单' }]
    : [
        { to: '/feedback/new', label: '提交反馈' },
        { to: '/feedback/mine', label: '我的反馈' },
      ],
)

function onRoleChange(role: DemoRole) {
  session.setRole(role)
  if (route.path === '/' || !navItemsFor(role).some((item) => route.path.startsWith(item.to))) {
    router.push(role === 'GOVERNANCE_ADMIN' ? '/admin/governance/tickets' : '/feedback/new')
  }
}

function navItemsFor(role: DemoRole) {
  return role === 'GOVERNANCE_ADMIN'
    ? [{ to: '/admin/governance/tickets', label: '治理工单' }]
    : [
        { to: '/feedback/new', label: '提交反馈' },
        { to: '/feedback/mine', label: '我的反馈' },
      ]
}
</script>

<template>
  <div class="app-shell">
    <header class="shell-header">
      <div class="shell-brand">
        <span class="brand-mark" aria-hidden="true">座</span>
        <div>
          <strong>校园智能寻座平台</strong>
          <span class="brand-module">模块 E · 反馈与治理</span>
        </div>
      </div>
      <div class="shell-role">
        <label for="demo-role">当前身份</label>
        <el-select
          id="demo-role"
          :model-value="session.role"
          size="small"
          style="width: 150px"
          @change="onRoleChange"
        >
          <el-option label="学生" value="STUDENT" />
          <el-option label="治理管理员" value="GOVERNANCE_ADMIN" />
        </el-select>
      </div>
    </header>

    <div class="demo-notice">
      TEST 演示环境：身份切换仅用于验收展示，正式环境由统一网关完成登录与鉴权。
    </div>

    <div class="shell-body">
      <nav class="shell-nav" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.to"
          :to="item.to"
          class="nav-link"
          active-class="nav-link-active"
        >
          {{ item.label }}
        </RouterLink>
      </nav>
      <main class="shell-main">
        <RouterView />
      </main>
    </div>
  </div>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}
.shell-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  padding: 12px 24px;
  background: var(--c-primary);
  color: #fff;
}
.shell-brand {
  display: flex;
  align-items: center;
  gap: 10px;
}
.brand-mark {
  width: 34px;
  height: 34px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.18);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-weight: 700;
}
.brand-module {
  display: block;
  font-size: 12px;
  opacity: 0.8;
}
.shell-role {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
.demo-notice {
  background: #fff7e6;
  color: #7a4a00;
  font-size: 13px;
  padding: 7px 24px;
  border-bottom: 1px solid #f0d7a8;
}
.shell-body {
  width: 100%;
  max-width: 1180px;
  margin: 0 auto;
  padding: 20px 24px 40px;
  display: grid;
  grid-template-columns: 180px minmax(0, 1fr);
  gap: 20px;
  align-items: start;
}
.shell-nav {
  background: var(--c-surface);
  border: 1px solid var(--c-border);
  border-radius: var(--radius);
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.nav-link {
  display: block;
  padding: 10px 12px;
  border-radius: 6px;
  color: var(--c-text);
  font-size: 14px;
}
.nav-link:hover {
  background: #eef3f9;
}
.nav-link-active {
  background: var(--c-primary);
  color: #fff;
}
.shell-main {
  min-width: 0;
}
@media (max-width: 760px) {
  .shell-header {
    padding: 10px 14px;
    flex-wrap: wrap;
  }
  .demo-notice {
    padding: 7px 14px;
  }
  .shell-body {
    grid-template-columns: 1fr;
    padding: 14px;
    gap: 12px;
  }
  .shell-nav {
    flex-direction: row;
    overflow-x: auto;
  }
}
</style>

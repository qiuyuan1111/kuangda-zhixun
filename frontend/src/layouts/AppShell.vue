<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { DEMO_ROLE_OPTIONS, useSessionStore, type DemoRole } from '@/stores/session'
import Glyph from '@/studio/Glyph.vue'
import { classroom } from '@/studio/context'
const route = useRoute()
const router = useRouter()
const session = useSessionStore()
const role = computed(() => DEMO_ROLE_OPTIONS.find(r => r.value === session.role)!)
const pages = (who: DemoRole) => router.getRoutes()
  .filter(r => r.meta.navLabel && (!r.meta.roles || r.meta.roles.includes(who)))
  // 详情和提交页从选座过程进入，保留原路由兼容原有链接。
  .filter(r => r.name !== 'seatmap-room-demo' && r.name !== 'feedback-new')
  .sort((a,b) => (a.meta.navOrder ?? 99)-(b.meta.navOrder ?? 99))
const items = computed(() => pages(session.role))
function changeRole(value: DemoRole) {
  session.setRole(value)
  void router.push(pages(value)[0]?.path ?? '/403')
}
function active(path: string) {
  if (path === '/search') return route.path.startsWith('/rooms/') || route.path === '/search'
  if (path === '/feedback/mine') return route.path.startsWith('/feedback/')
  return path === route.path
}
</script>
<template>
  <header class="mast">
    <div class="wrap bar">
      <RouterLink class="brand" to="/" aria-label="矿大寻座首页">
        <svg width="37" height="37" viewBox="0 0 40 40" fill="none" aria-hidden="true">
          <rect width="40" height="40" rx="12" fill="#006B59"/>
          <path d="M8 14l12-6 12 6-12 6z" fill="#F4CA7D"/>
          <path d="M11 19v6l9 4 9-4v-6M14 28v3m12-3v3" stroke="white" stroke-width="2.8" stroke-linejoin="round" stroke-linecap="round"/>
        </svg>
        矿大寻座
      </RouterLink>
      <nav class="tabs" aria-label="主导航">
        <RouterLink v-for="page in items" :key="page.path" :to="page.path" :class="{here:active(page.path)}">{{ page.meta.navLabel }}</RouterLink>
      </nav>
      <div class="account">
        <span class="test-flag" v-if="classroom.start">十路云端联调</span>
        <el-dropdown trigger="click" placement="bottom-end" @command="changeRole">
          <button type="button" class="identity" aria-label="切换身份"><i class="avatar"><Glyph :name="session.isStudent?'Reading':'User'" :size="17"/></i>{{role.label}}<Glyph name="ArrowDown" :size="14"/></button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-for="item in DEMO_ROLE_OPTIONS" :command="item.value" :key="item.value" :class="{chosen:role.value===item.value}">
                <span class="opt">{{item.label}}<Glyph v-if="role.value===item.value" name="Check" :size="16"/></span>
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </div>
  </header>
  <main class="wrap stage"><RouterView /></main>
</template>
<style scoped>
.mast{background:#fff;border-bottom:1px solid var(--line)}
.bar,.tabs,.account,.brand,.identity,.opt{display:flex;align-items:center}
.bar{height:74px;gap:60px}
.brand{color:#123c36;font-size:21px;font-weight:800;gap:11px;letter-spacing:1px;white-space:nowrap}
.tabs{align-self:stretch;gap:34px}
.tabs a{position:relative;height:100%;display:flex;align-items:center;color:#5a6867;font-size:15px;white-space:nowrap}
.tabs .here{color:var(--teal);font-weight:700}
.tabs .here:after{content:'';position:absolute;bottom:0;height:3px;background:var(--teal);border-radius:4px;left:4px;right:4px}
.account{margin-left:auto;gap:22px}.test-flag{color:#776041;font-size:12px;background:#fff5df;border:1px solid #f2e5cb;padding:4px 10px;border-radius:6px}
.identity{background:none;padding:4px 0;gap:9px;color:var(--ink);font-weight:600}
.avatar{display:grid;place-items:center;background:#deefe9;color:var(--teal);border-radius:50%;width:33px;height:33px}
.opt{width:134px;justify-content:space-between;line-height:30px}.chosen{color:var(--teal)}
@media(max-width:760px){.bar{height:auto;flex-wrap:wrap;gap:0;padding:12px 0 0}.tabs{order:3;height:44px;width:100%;gap:26px;margin-top:3px}.tabs a{font-size:14px}.brand{font-size:18px;gap:7px}.brand svg{width:31px;height:31px}.identity{gap:6px;font-size:13px}.account{gap:10px}.test-flag{padding:3px 6px;font-size:10px}.avatar{display:none}}
@media(max-width:345px){.test-flag{display:none}}
</style>

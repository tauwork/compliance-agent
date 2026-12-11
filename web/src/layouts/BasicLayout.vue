<template>
  <el-container class="shell">
    <el-aside :width="collapsed ? '64px' : '216px'" class="side">
      <div class="logo" :class="{ 'is-collapsed': collapsed }">
        <img class="mark" :src="logoUrl" alt="合规智能体" />
        <div v-show="!collapsed" class="logo-text">
          <div class="t1">合规智能体</div>
          <div class="t2">国资监管-政策法规</div>
        </div>
      </div>
      <el-menu :key="menuKey" :default-active="active" :default-openeds="opened" :collapse="collapsed"
               :collapse-transition="false" router class="menu" @open="onOpen" @close="onClose">
        <el-sub-menu v-for="group in visible" :key="group.key" :index="group.key">
          <template #title>
            <svg viewBox="0 0 24 24" class="ico group-ico" aria-hidden="true"><path :d="group.icon" /></svg>
            <span class="group">{{ group.label }}</span>
          </template>
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <svg viewBox="0 0 24 24" class="ico" aria-hidden="true"><path :d="item.icon" /></svg>
            <template #title>{{ item.title }}</template>
          </el-menu-item>
        </el-sub-menu>
      </el-menu>
    </el-aside>
    <el-container class="body">
      <el-header class="top">
        <div class="top-l">
          <button type="button" class="fold" :aria-label="collapsed ? '展开菜单' : '收起菜单'" @click="collapsed = !collapsed">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 7h16M4 12h16M4 17h16" /></svg>
          </button>
          <el-breadcrumb separator="/">
            <el-breadcrumb-item v-if="crumb.group">{{ crumb.group }}</el-breadcrumb-item>
            <el-breadcrumb-item>{{ crumb.title }}</el-breadcrumb-item>
          </el-breadcrumb>
        </div>
        <el-dropdown trigger="click" @command="switchUser">
          <span class="who"><i>{{ initial }}</i>{{ session.user?.displayName || '选择用户' }}</span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-for="u in switchable" :key="u.id" :command="u.id">
                {{ u.displayName }} · {{ u.roleName }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-header>
      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { session, setCurrentUser } from '../session'
import { menuGroups, menuItem } from '../router/menu'
import logoUrl from '../assets/logo.png'

const route = useRoute()
const router = useRouter()
const collapsed = ref(false)
const opened = ref(menuGroups.map(g => g.key))
const menuKey = ref(0)

const active = computed(() => route.meta.active || route.meta.access || route.path)
const switchable = computed(() => session.users.filter(u => u.enabled))
const initial = computed(() => (session.user?.displayName || '用').slice(0, 1))
const visible = computed(() => menuGroups
  .map(g => ({ ...g, items: g.items.filter(i => session.menus.includes(i.path)) }))
  .filter(g => g.items.length))
const crumb = computed(() => {
  const hit = menuItem(active.value)
  const title = route.meta.title || hit?.title || ''
  const group = hit?.group || ''
  return { group: group && group !== title ? group : '', title }
})

function ensureMenu() {
  if (!session.ready || !session.menus.length || route.meta.public) return
  const access = route.meta.access || route.path
  if (!session.menus.includes(access)) router.replace(session.menus[0])
}
watch(() => route.path, ensureMenu)
watch(() => session.menus.join('|'), () => {
  ensureMenu()
  menuKey.value += 1
})

async function switchUser(id) {
  if (id === session.user?.id) return
  await setCurrentUser(id)
}
function onOpen(key) {
  if (!opened.value.includes(key)) opened.value = [...opened.value, key]
}
function onClose(key) {
  opened.value = opened.value.filter(k => k !== key)
}
</script>

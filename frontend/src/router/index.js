import { createRouter, createWebHashHistory } from 'vue-router'

/**
 * 路由 path 必须与后端 getMenus() 声明的 path 完全一致，
 * 否则点击菜单即白屏（ADR-0001）。
 *
 * 两侧共用同一组常量：后端是 StardewMenuPaths，这里是 MENU_PATHS。
 * 修改时请同步，并有单测兜底（见 src/__tests__/routes.spec.js）。
 */
export const MENU_PATHS = {
  DASHBOARD: '/dashboard',
  PLAYERS: '/players',
  SAVES: '/saves',
  MODS: '/mods',
  CONSOLE: '/console',
}

const routes = [
  { path: '/', redirect: MENU_PATHS.DASHBOARD },
  { path: MENU_PATHS.DASHBOARD, name: 'dashboard', component: () => import('@/pages/Dashboard.vue') },
  { path: MENU_PATHS.PLAYERS, name: 'players', component: () => import('@/pages/Players.vue') },
  { path: MENU_PATHS.SAVES, name: 'saves', component: () => import('@/pages/Saves.vue') },
  { path: MENU_PATHS.MODS, name: 'mods', component: () => import('@/pages/Mods.vue') },
  { path: MENU_PATHS.CONSOLE, name: 'console', component: () => import('@/pages/Console.vue') },
]

export default createRouter({
  // Wujie 子应用使用 hash 路由（ADR-0003：只支持 wujie + dev 两种模式）
  history: createWebHashHistory(),
  routes,
})

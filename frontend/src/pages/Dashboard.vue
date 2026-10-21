<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { apiGet, apiPost, currentInstanceId } from '@/api/client'
import { toViewModel } from '@/utils/display'

const loading = ref(true)
const error = ref('')
const raw = ref(null)
const reloading = ref(false)
let timer = null

const vm = computed(() => toViewModel(raw.value))

async function load() {
  const instanceId = currentInstanceId()
  if (!instanceId) {
    error.value = '未选择实例，请先在平台中选择一个星露谷实例。'
    loading.value = false
    return
  }
  try {
    raw.value = await apiGet('/status', { query: { instanceId } })
    error.value = ''
  } catch (e) {
    error.value = e.message || '无法获取服务器状态'
  } finally {
    loading.value = false
  }
}

/**
 * 「重新加载存档」——只在世界未加载时出现。
 * 这是把「假绿」变成可操作状态的关键动作。
 */
async function reloadSave() {
  const instanceId = currentInstanceId()
  reloading.value = true
  try {
    await apiPost('/reload-save', { query: { instanceId } })
    await load()
  } catch (e) {
    error.value = e.message || '重新加载存档失败'
  } finally {
    reloading.value = false
  }
}

onMounted(() => {
  load()
  timer = setInterval(load, 10000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <section class="dashboard">
    <h2>概览</h2>

    <p v-if="loading" class="muted">正在读取状态…</p>

    <div v-else-if="error" class="alert alert--danger">
      <strong>无法读取状态</strong>
      <p>{{ error }}</p>
      <button class="btn" @click="load">重试</button>
    </div>

    <template v-else>
      <div class="health" :class="`health--${vm.tone}`">
        <span class="health__label">{{ vm.label }}</span>
        <span v-if="vm.healthText" class="health__text">{{ vm.healthText }}</span>
        <button
          v-if="vm.showReloadAction"
          class="btn btn--primary"
          :disabled="reloading"
          @click="reloadSave"
        >
          {{ reloading ? '正在加载…' : '重新加载存档' }}
        </button>
      </div>

      <dl class="cards">
        <div class="card">
          <dt>世界</dt>
          <dd>{{ vm.farmName }}</dd>
        </div>
        <div class="card">
          <dt>游戏内日期</dt>
          <dd>{{ vm.gameDate }}</dd>
        </div>
        <div class="card">
          <dt>游戏内时间</dt>
          <dd>
            {{ vm.gameTime }}
            <small v-if="vm.paused">（已暂停）</small>
          </dd>
        </div>
        <div class="card">
          <dt>在线玩家</dt>
          <dd>{{ vm.playerCountText }}</dd>
        </div>
        <div class="card">
          <dt>TPS</dt>
          <dd>{{ vm.tps }}</dd>
        </div>
        <div class="card">
          <dt>游戏版本</dt>
          <dd>{{ vm.gameVersion || '—' }}</dd>
        </div>
      </dl>

      <p v-if="vm.inviteCode" class="invite">
        邀请码：<code>{{ vm.inviteCode }}</code>
      </p>
    </template>
  </section>
</template>

<style scoped>
.muted { color: #888; }
.alert { padding: 12px 16px; border-radius: 6px; }
.alert--danger { background: #fef2f2; border: 1px solid #fecaca; }
.health { display: flex; align-items: center; gap: 12px; padding: 12px 16px; border-radius: 6px; }
.health--success { background: #f0fdf4; border: 1px solid #bbf7d0; }
.health--warning { background: #fffbeb; border: 1px solid #fde68a; }
.health--danger { background: #fef2f2; border: 1px solid #fecaca; }
.health--muted { background: #f5f5f5; border: 1px solid #e5e5e5; }
.health__label { font-weight: 600; }
.health__text { color: #555; flex: 1; }
.cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(160px, 1fr)); gap: 12px; margin: 16px 0; }
.card { padding: 12px; border: 1px solid #eee; border-radius: 6px; }
.card dt { color: #888; font-size: 12px; margin-bottom: 4px; }
.card dd { margin: 0; font-size: 18px; font-weight: 500; }
.invite { margin-top: 12px; }
.btn { padding: 6px 14px; border-radius: 4px; border: 1px solid #ddd; background: #fff; cursor: pointer; }
.btn--primary { background: #409eff; border-color: #409eff; color: #fff; }
.btn:disabled { opacity: 0.6; cursor: default; }
</style>

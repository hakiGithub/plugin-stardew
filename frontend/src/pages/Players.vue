<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { apiGet, apiPost, currentInstanceId } from '@/api/client'

const loading = ref(true)
const error = ref('')
const players = ref([])
const busy = ref('')
const message = ref('')

let timer = null

const onlineCount = computed(() => players.value.filter((p) => p.online).length)

async function load() {
  const instanceId = currentInstanceId()
  if (!instanceId) {
    error.value = '未选择实例，请先在平台中选择一个星露谷实例。'
    loading.value = false
    return
  }
  try {
    const data = await apiGet('/players', { query: { instanceId } })
    players.value = data.players || []
    error.value = ''
  } catch (e) {
    error.value = e.message || '无法读取玩家列表'
  } finally {
    loading.value = false
  }
}

async function kick(player, alsoBan) {
  const reason = window.prompt(
    alsoBan ? `踢出并封禁「${player.name}」，请填写理由：` : `踢出「${player.name}」，请填写理由：`
  )
  if (reason === null) {
    return
  }
  if (!window.confirm(alsoBan ? '确认踢出并封禁该玩家？' : '确认踢出该玩家？')) {
    return
  }

  const instanceId = currentInstanceId()
  busy.value = player.name
  message.value = ''
  try {
    await apiPost('/players/kick', {
      query: { instanceId },
      body: { playerName: player.name, alsoBan, reason },
    })
    message.value = alsoBan ? `已踢出并封禁 ${player.name}` : `已踢出 ${player.name}`
    await load()
  } catch (e) {
    error.value = e.message || '操作失败'
  } finally {
    busy.value = ''
  }
}

async function unban(player) {
  if (!window.confirm(`确认解封「${player.name}」？`)) {
    return
  }
  const instanceId = currentInstanceId()
  busy.value = player.name
  try {
    await apiPost('/players/unban', { query: { instanceId }, body: { playerName: player.name } })
    message.value = `已解封 ${player.name}`
  } catch (e) {
    error.value = e.message || '解封失败'
  } finally {
    busy.value = ''
  }
}

onMounted(() => {
  load()
  timer = setInterval(load, 15000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <section class="players">
    <header class="players__header">
      <h2>玩家</h2>
      <span class="count">在线 {{ onlineCount }} 人</span>
      <button class="btn" @click="load">刷新</button>
    </header>

    <p v-if="message" class="alert alert--success">{{ message }}</p>
    <p v-if="error" class="alert alert--danger">{{ error }}</p>

    <p v-if="loading" class="muted">正在读取玩家列表…</p>
    <p v-else-if="!players.length" class="muted">当前没有玩家在线。</p>

    <table v-else class="table">
      <thead>
        <tr>
          <th>玩家</th>
          <th>位置</th>
          <th>状态</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="p in players" :key="p.id">
          <td>{{ p.name }}</td>
          <td>{{ p.location || '—' }}</td>
          <td>
            <span :class="p.online ? 'ok' : 'muted'">{{ p.online ? '在线' : '离线' }}</span>
          </td>
          <td class="actions">
            <button class="btn btn--sm" :disabled="busy === p.name" @click="kick(p, false)">
              踢出
            </button>
            <button class="btn btn--sm btn--danger" :disabled="busy === p.name" @click="kick(p, true)">
              踢出并封禁
            </button>
            <button class="btn btn--sm" :disabled="busy === p.name" @click="unban(p)">解封</button>
          </td>
        </tr>
      </tbody>
    </table>

    <p class="hint">
      踢人与封禁需要 bridge 模组支持；若提示「模组可能未安装」，请确认实例已安装并重启。
    </p>
  </section>
</template>

<style scoped>
.muted { color: #888; }
.hint { color: #888; font-size: 13px; margin-top: 12px; }
.players__header { display: flex; align-items: center; gap: 12px; }
.count { color: #666; }
.alert { padding: 8px 12px; border-radius: 4px; margin: 8px 0; }
.alert--danger { background: #fef2f2; border: 1px solid #fecaca; }
.alert--success { background: #f0fdf4; border: 1px solid #bbf7d0; }
.table { width: 100%; border-collapse: collapse; }
.table th, .table td { text-align: left; padding: 8px 12px; border-bottom: 1px solid #eee; }
.ok { color: #15803d; }
.actions { display: flex; gap: 6px; }
.btn { padding: 6px 14px; border-radius: 4px; border: 1px solid #ddd; background: #fff; cursor: pointer; }
.btn--sm { padding: 2px 10px; font-size: 13px; }
.btn--danger { color: #dc2626; border-color: #fecaca; }
.btn:disabled { opacity: 0.5; cursor: not-allowed; }
</style>

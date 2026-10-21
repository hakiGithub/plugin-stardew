<script setup>
import { onMounted, ref } from 'vue'
import { apiGet, apiPost, currentInstanceId } from '@/api/client'
import { formatBytes, formatTimestamp } from '@/utils/display'

const loading = ref(true)
const error = ref('')
const message = ref('')
const backups = ref([])
const busy = ref('')

async function load() {
  const instanceId = currentInstanceId()
  if (!instanceId) {
    error.value = '未选择实例，请先在平台中选择一个星露谷实例。'
    loading.value = false
    return
  }
  try {
    const data = await apiGet('/backups', { query: { instanceId } })
    backups.value = data.backups || []
    error.value = ''
  } catch (e) {
    error.value = e.message || '无法读取备份列表'
  } finally {
    loading.value = false
  }
}

async function createBackup() {
  const instanceId = currentInstanceId()
  busy.value = 'create'
  message.value = ''
  error.value = ''
  try {
    const data = await apiPost('/backups', { query: { instanceId }, body: {} })
    message.value = `已创建备份：${data.fileName}`
    await load()
  } catch (e) {
    error.value = e.message || '创建备份失败'
  } finally {
    busy.value = ''
  }
}

async function restore(backup) {
  const warning =
    `确定要恢复到「${backup.fileName}」？\n\n` +
    '这会覆盖当前进度。恢复需要先停止实例，完成后会自动重新启动。\n' +
    '恢复前会自动创建一份当前状态的备份作为后路。'
  if (!window.confirm(warning)) {
    return
  }

  const instanceId = currentInstanceId()
  busy.value = backup.fileName
  message.value = ''
  error.value = ''
  try {
    await apiPost('/backups/restore', {
      query: { instanceId },
      body: { fileName: backup.fileName, restart: true },
    })
    message.value = `已恢复备份 ${backup.fileName}，实例正在重启`
    await load()
  } catch (e) {
    error.value = e.message || '恢复失败'
  } finally {
    busy.value = ''
  }
}

/* ---------------- 自动备份 ---------------- */

const autoBackup = ref({ configured: false })
const intervalHours = ref(6)
const keepCount = ref(7)

async function loadAutoBackup() {
  const instanceId = currentInstanceId()
  if (!instanceId) return
  try {
    autoBackup.value = await apiGet('/auto-backup', { query: { instanceId } })
  } catch {
    autoBackup.value = { configured: false }
  }
}

async function saveAutoBackup() {
  const instanceId = currentInstanceId()
  busy.value = 'auto'
  message.value = ''
  error.value = ''
  try {
    await apiPost('/auto-backup', {
      query: { instanceId },
      body: { intervalHours: Number(intervalHours.value), keepCount: Number(keepCount.value) },
    })
    message.value = `已设置：每 ${intervalHours.value} 小时备份一次，保留 ${keepCount.value} 份`
    await loadAutoBackup()
  } catch (e) {
    error.value = e.message || '保存自动备份配置失败'
  } finally {
    busy.value = ''
  }
}

async function disableAutoBackup() {
  if (!window.confirm('确定关闭自动备份？已有的备份不会被删除。')) {
    return
  }
  const instanceId = currentInstanceId()
  busy.value = 'auto'
  try {
    await apiPost('/auto-backup/disable', { query: { instanceId } })
    message.value = '已关闭自动备份'
    await loadAutoBackup()
  } catch (e) {
    error.value = e.message || '关闭失败'
  } finally {
    busy.value = ''
  }
}

onMounted(() => {
  load()
  loadAutoBackup()
})
</script>

<template>
  <section class="saves">
    <header class="saves__header">
      <h2>存档与备份</h2>
      <button class="btn btn--primary" :disabled="busy === 'create'" @click="createBackup">
        {{ busy === 'create' ? '创建中…' : '立即备份' }}
      </button>
      <button class="btn" @click="load">刷新</button>
    </header>

    <p v-if="message" class="alert alert--success">{{ message }}</p>
    <p v-if="error" class="alert alert--danger">{{ error }}</p>

    <p class="hint">
      恢复会先停止实例，覆盖存档后再启动——在运行中的世界里直接覆盖会损坏存档。
    </p>

    <p v-if="loading" class="muted">正在读取备份列表…</p>
    <p v-else-if="!backups.length" class="muted">还没有备份。建议先创建一个。</p>

    <table v-else class="table">
      <thead>
        <tr>
          <th>备份文件</th>
          <th>大小</th>
          <th>时间</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="b in backups" :key="b.fileName">
          <td>{{ b.fileName }}</td>
          <td>{{ formatBytes(b.sizeBytes) }}</td>
          <td>{{ formatTimestamp(b.modifiedUtc) }}</td>
          <td>
            <button class="btn btn--sm btn--danger" :disabled="busy === b.fileName" @click="restore(b)">
              {{ busy === b.fileName ? '恢复中…' : '恢复' }}
            </button>
          </td>
        </tr>
      </tbody>
    </table>

    <section class="auto-backup">
      <h3>自动备份</h3>
      <p class="hint">
        由平台的定时计划体系执行，运行历史可在「任务中心 → 定时计划」查看。
      </p>
      <p v-if="autoBackup.configured" class="status">
        已启用：<code>{{ autoBackup.cron }}</code>
      </p>
      <p v-else class="status muted">未启用</p>

      <div class="auto-backup__form">
        <label>
          每
          <input v-model.number="intervalHours" type="number" min="1" max="168" /> 小时备份一次
        </label>
        <label>
          保留
          <input v-model.number="keepCount" type="number" min="1" max="100" /> 份
        </label>
        <button class="btn btn--primary" :disabled="busy === 'auto'" @click="saveAutoBackup">
          {{ autoBackup.configured ? '更新' : '启用' }}
        </button>
        <button
          v-if="autoBackup.configured"
          class="btn"
          :disabled="busy === 'auto'"
          @click="disableAutoBackup"
        >
          关闭
        </button>
      </div>
    </section>
  </section>
</template>

<style scoped>
.muted { color: #888; }
.hint { color: #888; font-size: 13px; }
.saves__header { display: flex; align-items: center; gap: 12px; }
.alert { padding: 8px 12px; border-radius: 4px; margin: 8px 0; }
.alert--danger { background: #fef2f2; border: 1px solid #fecaca; }
.alert--success { background: #f0fdf4; border: 1px solid #bbf7d0; }
.table { width: 100%; border-collapse: collapse; margin-top: 12px; }
.table th, .table td { text-align: left; padding: 8px 12px; border-bottom: 1px solid #eee; }
.btn { padding: 6px 14px; border-radius: 4px; border: 1px solid #ddd; background: #fff; cursor: pointer; }
.btn--sm { padding: 2px 10px; font-size: 13px; }
.btn--primary { background: #409eff; border-color: #409eff; color: #fff; }
.btn--danger { color: #dc2626; border-color: #fecaca; }
.btn:disabled { opacity: 0.5; cursor: not-allowed; }
.auto-backup { margin-top: 28px; padding-top: 16px; border-top: 1px solid #eee; }
.auto-backup__form { display: flex; gap: 16px; align-items: center; flex-wrap: wrap; }
.auto-backup__form input { width: 72px; padding: 4px 8px; border: 1px solid #ddd; border-radius: 4px; }
.status { font-size: 13px; color: #444; }
</style>

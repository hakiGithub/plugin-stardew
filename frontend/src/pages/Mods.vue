<script setup>
import { computed, onMounted, ref } from 'vue'
import { apiDelete, apiGet, apiPut, currentInstanceId } from '@/api/client'

const loading = ref(true)
const error = ref('')
const mods = ref([])
const requiresRestart = ref(true)

const editing = ref(null)
const editContent = ref('')
const editError = ref('')
const saving = ref(false)

const builtInCount = computed(() => mods.value.filter((m) => m.builtIn).length)

async function load() {
  const instanceId = currentInstanceId()
  if (!instanceId) {
    error.value = '未选择实例，请先在平台中选择一个星露谷实例。'
    loading.value = false
    return
  }
  loading.value = true
  try {
    const data = await apiGet('/mods', { query: { instanceId } })
    mods.value = data.mods || []
    requiresRestart.value = data.requiresRestartToApply !== false
    error.value = ''
  } catch (e) {
    error.value = e.message || '无法读取模组列表'
  } finally {
    loading.value = false
  }
}

async function removeMod(mod) {
  if (!window.confirm(`确定删除模组「${mod.name}」？此操作不可撤销。`)) {
    return
  }
  const instanceId = currentInstanceId()
  try {
    await apiDelete(`/mods/${encodeURIComponent(mod.folderName)}`, { query: { instanceId } })
    await load()
  } catch (e) {
    error.value = e.message || '删除失败'
  }
}

async function openConfig(mod) {
  const instanceId = currentInstanceId()
  editing.value = mod
  editError.value = ''
  try {
    const data = await apiGet(`/mods/${encodeURIComponent(mod.folderName)}/config`, {
      query: { instanceId },
    })
    editContent.value = data.content || ''
  } catch (e) {
    editError.value = e.message || '无法读取配置'
    editContent.value = ''
  }
}

async function saveConfig() {
  const instanceId = currentInstanceId()
  saving.value = true
  editError.value = ''
  try {
    await apiPut(`/mods/${encodeURIComponent(editing.value.folderName)}/config`, {
      query: { instanceId },
      body: { content: editContent.value },
    })
    editing.value = null
  } catch (e) {
    editError.value = e.message || '保存失败'
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <section class="mods">
    <header class="mods__header">
      <h2>模组</h2>
      <button class="btn" @click="load">刷新</button>
    </header>

    <p v-if="requiresRestart && mods.length" class="notice">
      安装或删除模组后需要<b>重启实例</b>才会生效。
    </p>

    <p v-if="loading" class="muted">正在读取模组列表…</p>

    <div v-else-if="error" class="alert alert--danger">
      <strong>出错了</strong>
      <p>{{ error }}</p>
    </div>

    <p v-else-if="!mods.length" class="muted">还没有安装任何模组。</p>

    <table v-else class="table">
      <thead>
        <tr>
          <th>名称</th>
          <th>版本</th>
          <th>作者</th>
          <th>状态</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="mod in mods" :key="mod.folderName">
          <td>
            {{ mod.name }}
            <span v-if="mod.builtIn" class="badge">内置</span>
            <div v-if="mod.problem" class="problem">{{ mod.problem }}</div>
          </td>
          <td>{{ mod.version || '—' }}</td>
          <td>{{ mod.author || '—' }}</td>
          <td>
            <span v-if="mod.compatible === false" class="warn">与当前版本不兼容</span>
            <span v-else-if="mod.compatible === true" class="ok">兼容</span>
            <span v-else class="muted">—</span>
          </td>
          <td class="actions">
            <button class="btn btn--sm" @click="openConfig(mod)">配置</button>
            <button
              class="btn btn--sm btn--danger"
              :disabled="!mod.deletable"
              :title="mod.builtIn ? '内置模组不可删除' : ''"
              @click="removeMod(mod)"
            >
              删除
            </button>
          </td>
        </tr>
      </tbody>
    </table>

    <p v-if="!loading && !error" class="summary">共 {{ mods.length }} 个模组，其中内置 {{ builtInCount }} 个。</p>

    <div v-if="editing" class="modal">
      <div class="modal__body">
        <h3>{{ editing.name }} 的配置</h3>
        <p v-if="editError" class="alert alert--danger">{{ editError }}</p>
        <textarea v-model="editContent" rows="16" spellcheck="false"></textarea>
        <div class="modal__actions">
          <button class="btn" @click="editing = null">取消</button>
          <button class="btn btn--primary" :disabled="saving" @click="saveConfig">
            {{ saving ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.muted { color: #888; }
.notice { background: #fffbeb; border: 1px solid #fde68a; padding: 8px 12px; border-radius: 4px; }
.alert { padding: 12px 16px; border-radius: 6px; }
.alert--danger { background: #fef2f2; border: 1px solid #fecaca; }
.table { width: 100%; border-collapse: collapse; }
.table th, .table td { text-align: left; padding: 8px 12px; border-bottom: 1px solid #eee; }
.badge { font-size: 11px; background: #eef2ff; color: #4338ca; padding: 1px 6px; border-radius: 3px; margin-left: 6px; }
.problem { color: #b45309; font-size: 12px; }
.warn { color: #b45309; }
.ok { color: #15803d; }
.actions { display: flex; gap: 6px; }
.btn { padding: 6px 14px; border-radius: 4px; border: 1px solid #ddd; background: #fff; cursor: pointer; }
.btn--sm { padding: 2px 10px; font-size: 13px; }
.btn--primary { background: #409eff; border-color: #409eff; color: #fff; }
.btn--danger { color: #dc2626; border-color: #fecaca; }
.btn:disabled { opacity: 0.5; cursor: not-allowed; }
.summary { color: #888; margin-top: 12px; }
.modal { position: fixed; inset: 0; background: rgba(0,0,0,.35); display: flex; align-items: center; justify-content: center; }
.modal__body { background: #fff; padding: 20px; border-radius: 8px; width: min(720px, 90vw); }
.modal__body textarea { width: 100%; font-family: monospace; font-size: 13px; }
.modal__actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 12px; }
</style>

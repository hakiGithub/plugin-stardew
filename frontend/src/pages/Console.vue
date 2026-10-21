<script setup>
import { computed, onMounted, onUnmounted, ref, nextTick } from 'vue'
import { apiGet, apiPost, currentInstanceId } from '@/api/client'

const CATEGORIES = [
  { key: 'all', label: '全部' },
  { key: 'server', label: '服务器' },
  { key: 'error', label: '错误' },
]

const loading = ref(true)
const error = ref('')
const category = ref('all')
const search = ref('')
const lines = ref([])
const available = ref(true)
const unavailableReason = ref('')
const autoScroll = ref(true)
const logBox = ref(null)

const actions = ref([])
const running = ref('')
const actionError = ref('')
const actionMessage = ref('')

let timer = null
let searchTimer = null

const hasLines = computed(() => lines.value.length > 0)

async function loadLogs() {
  const instanceId = currentInstanceId()
  if (!instanceId) {
    error.value = '未选择实例，请先在平台中选择一个星露谷实例。'
    loading.value = false
    return
  }
  try {
    const data = await apiGet('/logs', {
      query: { instanceId, category: category.value, lines: 300, search: search.value || undefined },
    })
    lines.value = data.lines || []
    available.value = data.available !== false
    unavailableReason.value = data.message || ''
    error.value = ''
    if (autoScroll.value) {
      await nextTick()
      if (logBox.value) {
        logBox.value.scrollTop = logBox.value.scrollHeight
      }
    }
  } catch (e) {
    error.value = e.message || '无法读取日志'
  } finally {
    loading.value = false
  }
}

async function loadActions() {
  try {
    const data = await apiGet('/console/actions')
    actions.value = data.actions || []
  } catch {
    actions.value = []
  }
}

function switchCategory(key) {
  category.value = key
  loadLogs()
}

function onSearchInput() {
  // 300ms 防抖：避免每次按键都打一次后端
  clearTimeout(searchTimer)
  searchTimer = setTimeout(loadLogs, 300)
}

async function runAction(action) {
  const argument = action.argumentHint === '无参数' ? undefined : window.prompt(`${action.label}：${action.argumentHint}`)
  if (argument === null) {
    return
  }
  if (action.dangerous && !window.confirm(`确定执行「${action.label}」？`)) {
    return
  }

  const instanceId = currentInstanceId()
  running.value = action.key
  actionError.value = ''
  actionMessage.value = ''
  try {
    await apiPost('/console/execute', {
      query: { instanceId },
      body: { action: action.key, argument },
    })
    actionMessage.value = `「${action.label}」已执行`
    await loadLogs()
  } catch (e) {
    actionError.value = e.message || '执行失败'
  } finally {
    running.value = ''
  }
}

onMounted(() => {
  loadActions()
  loadLogs()
  timer = setInterval(loadLogs, 5000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
  clearTimeout(searchTimer)
})
</script>

<template>
  <section class="console">
    <h2>日志与控制台</h2>

    <div class="tabs">
      <button
        v-for="c in CATEGORIES"
        :key="c.key"
        class="tab"
        :class="{ 'tab--active': category === c.key }"
        @click="switchCategory(c.key)"
      >
        {{ c.label }}
      </button>
      <input
        v-model="search"
        class="search"
        placeholder="搜索关键字…"
        @input="onSearchInput"
      />
      <label class="auto">
        <input v-model="autoScroll" type="checkbox" /> 自动滚动
      </label>
    </div>

    <p v-if="error" class="alert alert--danger">{{ error }}</p>
    <p v-else-if="!available" class="alert alert--info">{{ unavailableReason || '暂无日志' }}</p>
    <p v-else-if="loading" class="muted">正在读取日志…</p>
    <p v-else-if="!hasLines" class="muted">没有匹配的日志行。</p>

    <pre ref="logBox" v-show="hasLines" class="log">{{ lines.join('\n') }}</pre>

    <section class="actions">
      <h3>运维动作</h3>
      <p class="hint">
        控制台只提供预定义动作，不支持任意命令输入——这些动作以外的事情请用 VNC。
      </p>
      <p v-if="actionError" class="alert alert--danger">{{ actionError }}</p>
      <p v-if="actionMessage" class="alert alert--success">{{ actionMessage }}</p>
      <div class="actions__row">
        <button
          v-for="a in actions"
          :key="a.key"
          class="btn"
          :class="{ 'btn--danger': a.dangerous }"
          :disabled="running === a.key"
          @click="runAction(a)"
        >
          {{ running === a.key ? '执行中…' : a.label }}
        </button>
      </div>
    </section>
  </section>
</template>

<style scoped>
.muted { color: #888; }
.hint { color: #888; font-size: 13px; }
.alert { padding: 8px 12px; border-radius: 4px; margin: 8px 0; }
.alert--danger { background: #fef2f2; border: 1px solid #fecaca; }
.alert--info { background: #f0f9ff; border: 1px solid #bae6fd; }
.alert--success { background: #f0fdf4; border: 1px solid #bbf7d0; }
.tabs { display: flex; gap: 8px; align-items: center; margin-bottom: 12px; }
.tab { padding: 4px 12px; border: 1px solid #ddd; background: #fff; border-radius: 4px; cursor: pointer; }
.tab--active { background: #409eff; border-color: #409eff; color: #fff; }
.search { flex: 1; padding: 4px 10px; border: 1px solid #ddd; border-radius: 4px; }
.auto { font-size: 13px; color: #666; display: flex; align-items: center; gap: 4px; }
.log {
  background: #1e1e1e; color: #ddd; padding: 12px; border-radius: 6px;
  max-height: 420px; overflow: auto; font-size: 12px; line-height: 1.5;
  white-space: pre-wrap; word-break: break-all;
}
.actions { margin-top: 20px; }
.actions__row { display: flex; gap: 8px; flex-wrap: wrap; }
.btn { padding: 6px 14px; border-radius: 4px; border: 1px solid #ddd; background: #fff; cursor: pointer; }
.btn--danger { color: #dc2626; border-color: #fecaca; }
.btn:disabled { opacity: 0.6; cursor: default; }
</style>

/**
 * 平台 API 调用封装。
 *
 * 约定：
 * - 所有插件接口都在 /api/plugin/stardew/ 前缀下
 * - token 由宿主注入（Wujie 通信或 URL 参数），不从 localStorage 自取
 */

const PLUGIN_PREFIX = '/api/plugin/stardew'

/**
 * 读取宿主注入的上下文。
 * Wujie 模式下由宿主经 props 传入；开发模式（dev）从 URL 查询参数取。
 */
export function detectMode() {
  const params = new URLSearchParams(window.location.search)
  return params.has('instanceId') ? 'wujie' : 'dev'
}

/**
 * 当前选中的实例 id。
 */
export function currentInstanceId() {
  const params = new URLSearchParams(window.location.search)
  return params.get('instanceId') || sessionStorage.getItem('stardew_instanceId') || null
}

/**
 * 统一的 API 请求。失败时抛出带状态码与后端消息的错误。
 */
export async function apiGet(path, options = {}) {
  const url = new URL(PLUGIN_PREFIX + path, window.location.origin)
  Object.entries(options.query || {}).forEach(([k, v]) => {
    if (v !== undefined && v !== null) url.searchParams.set(k, v)
  })

  const resp = await fetch(url.toString(), {
    method: 'GET',
    headers: { Accept: 'application/json' },
    credentials: 'include',
  })

  if (!resp.ok) {
    throw new Error(`请求失败（${resp.status}）`)
  }
  const body = await resp.json()
  // 平台统一响应包裹：{ code, message, data }
  return body && Object.prototype.hasOwnProperty.call(body, 'data') ? body.data : body
}

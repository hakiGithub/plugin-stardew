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
  return request('GET', path, options)
}

/**
 * POST 请求，常用于触发动作（重新加载存档、创建备份等）。
 */
export async function apiPost(path, options = {}) {
  return request('POST', path, options)
}

export async function apiDelete(path, options = {}) {
  return request('DELETE', path, options)
}

export async function apiPut(path, options = {}) {
  return request('PUT', path, options)
}

async function request(method, path, options) {
  const url = new URL(PLUGIN_PREFIX + path, window.location.origin)
  Object.entries(options.query || {}).forEach(([k, v]) => {
    if (v !== undefined && v !== null) url.searchParams.set(k, v)
  })

  const resp = await fetch(url.toString(), {
    method,
    headers: {
      Accept: 'application/json',
      ...(options.body ? { 'Content-Type': 'application/json' } : {}),
    },
    body: options.body ? JSON.stringify(options.body) : undefined,
    credentials: 'include',
  })

  if (!resp.ok) {
    // 尽量把后端的可读错误带出来，而不是只给一个状态码
    let message = `请求失败（${resp.status}）`
    try {
      const body = await resp.json()
      if (body && body.message) {
        message = body.message
      }
    } catch {
      // 响应不是 JSON，保留状态码文案
    }
    throw new Error(message)
  }

  if (resp.status === 204) {
    return null
  }
  const body = await resp.json()
  // 平台统一响应包裹：{ code, message, data }
  return body && Object.prototype.hasOwnProperty.call(body, 'data') ? body.data : body
}

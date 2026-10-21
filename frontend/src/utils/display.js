/**
 * 展示层的纯函数。
 *
 * <p>抽出来是为了可测：时间格式化与「未知 vs 0」的区分是本页最容易出错、
 * 也最容易被写成内联字符串的地方。
 */

const SEASON_LABELS = {
  spring: '春',
  summer: '夏',
  fall: '秋',
  winter: '冬',
}

/**
 * 把星露谷的游戏内时间（24 小时制整数，如 1430）格式化为 HH:mm。
 *
 * <p>游戏内时间不是真实时钟：1430 表示 14:30，但 2400 以上（凌晨）也存在，
 * 且小时段的最大分钟是 50（游戏按 10 分钟为步长）。
 */
export function formatGameTime(timeOfDay) {
  if (timeOfDay === null || timeOfDay === undefined || timeOfDay <= 0) {
    return '—'
  }
  const hours = Math.floor(timeOfDay / 100)
  const minutes = timeOfDay % 100
  return `${String(hours).padStart(2, '0')}:${String(minutes).padStart(2, '0')}`
}

/**
 * 格式化游戏内日期，形如「第 3 年 秋月 12 日」。
 */
export function formatGameDate({ year, season, day } = {}) {
  const seasonLabel = SEASON_LABELS[season] || season || '—'
  const yearPart = year > 0 ? `第 ${year} 年 ` : ''
  const dayPart = day > 0 ? `${day} 日` : ''
  if (!yearPart && !dayPart) {
    return '—'
  }
  return `${yearPart}${seasonLabel}${dayPart ? ' ' + dayPart : ''}`.trim()
}

/**
 * 呈现玩家数。
 *
 * <p><b>关键区分：</b>null 表示「不知道」（世界未加载或不可达），0 表示「确实没人」。
 * 把 null 显示成 0 会让用户误判服务器状态。
 */
export function formatPlayerCount(count, max) {
  if (count === null || count === undefined) {
    return '未知'
  }
  if (max !== null && max !== undefined && max > 0) {
    return `${count} / ${max}`
  }
  return String(count)
}

/**
 * 健康等级到展示样式与文案的映射。
 */
export const HEALTH_PRESENTATION = {
  DOWN: { label: '未运行', tone: 'danger', actionable: false },
  LOADED_NO_WORLD: { label: '世界未加载', tone: 'warning', actionable: true },
  DEGRADED: { label: '联机异常', tone: 'warning', actionable: false },
  HEALTHY: { label: '运行正常', tone: 'success', actionable: false },
}

export function healthPresentation(health) {
  return HEALTH_PRESENTATION[health] || { label: '未知状态', tone: 'muted', actionable: false }
}

/**
 * 把字节数格式化为人类可读。
 */
export function formatBytes(bytes) {
  if (bytes === null || bytes === undefined || bytes < 0) {
    return '—'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  const units = ['KB', 'MB', 'GB', 'TB']
  let value = bytes / 1024
  let unitIndex = 0
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024
    unitIndex += 1
  }
  return `${value.toFixed(1)} ${units[unitIndex]}`
}

/**
 * 格式化 ISO 时间戳为本地时间。
 *
 * <p>无法解析时原样返回，而不是显示 "Invalid Date"。
 */
export function formatTimestamp(iso) {
  if (!iso) {
    return '—'
  }
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return String(iso)
  }
  const pad = (n) => String(n).padStart(2, '0')
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ` +
    `${pad(date.getHours())}:${pad(date.getMinutes())}`
  )
}

/**
 * 把游戏内时间（1430 → "14:30"）与 TPS 数值等格式化辅助合并，供页面直接消费。
 */
export function toViewModel(statusView) {
  const status = statusView?.status || {}
  const health = status.health || 'DOWN'
  return {
    health,
    ...healthPresentation(health),
    healthText: statusView?.healthText || '',
    farmName: status.farmName || '—',
    serverName: status.serverName || '',
    gameTime: formatGameTime(status.timeOfDay),
    gameDate: formatGameDate(status),
    playerCountText: formatPlayerCount(status.playerCount, status.maxPlayers),
    tps: status.tps ? status.tps.toFixed(1) : '—',
    paused: Boolean(status.paused),
    inviteCode: status.inviteCode || '',
    gameVersion: status.gameVersion || '',
    // 只有世界加载后才给「重新加载存档」的动作
    showReloadAction: health === 'LOADED_NO_WORLD',
  }
}

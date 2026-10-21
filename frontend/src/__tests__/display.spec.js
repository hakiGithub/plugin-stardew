import { describe, it, expect } from 'vitest'
import {
  formatGameTime,
  formatGameDate,
  formatPlayerCount,
  formatBytes,
  formatTimestamp,
  healthPresentation,
  toViewModel,
} from '../utils/display'

describe('formatGameTime', () => {
  it('格式化标准时间', () => {
    expect(formatGameTime(1430)).toBe('14:30')
    expect(formatGameTime(900)).toBe('09:00')
    expect(formatGameTime(600)).toBe('06:00')
  })

  it('0 或空值显示为破折号，不显示 00:00', () => {
    expect(formatGameTime(0)).toBe('—')
    expect(formatGameTime(null)).toBe('—')
    expect(formatGameTime(undefined)).toBe('—')
  })
})

describe('formatGameDate', () => {
  it('完整日期', () => {
    expect(formatGameDate({ year: 3, season: 'fall', day: 12 })).toBe('第 3 年 秋 12 日')
  })

  it('季节未知时回退到原值', () => {
    expect(formatGameDate({ year: 1, season: 'mystery', day: 5 })).toContain('mystery')
  })

  it('全空显示为破折号', () => {
    expect(formatGameDate({})).toBe('—')
    expect(formatGameDate()).toBe('—')
  })
})

describe('formatPlayerCount', () => {
  it('有上限时显示分数', () => {
    expect(formatPlayerCount(2, 8)).toBe('2 / 8')
  })

  it('无上限时只显示人数', () => {
    expect(formatPlayerCount(3, null)).toBe('3')
  })

  it('null 是「未知」，不是 0 —— 这是防止误导的关键', () => {
    expect(formatPlayerCount(null, 8)).toBe('未知')
    expect(formatPlayerCount(undefined, 8)).toBe('未知')
  })

  it('真实的 0 仍显示 0', () => {
    expect(formatPlayerCount(0, 8)).toBe('0 / 8')
  })
})

describe('healthPresentation', () => {
  it('世界未加载是可操作状态', () => {
    const p = healthPresentation('LOADED_NO_WORLD')
    expect(p.actionable).toBe(true)
    expect(p.tone).toBe('warning')
  })

  it('健康不是可操作状态', () => {
    expect(healthPresentation('HEALTHY').actionable).toBe(false)
  })

  it('未知等级有兜底', () => {
    expect(healthPresentation('SOMETHING_NEW').label).toBe('未知状态')
  })
})

describe('toViewModel', () => {
  it('世界未加载时显示重新加载动作，且玩家数为未知', () => {
    const vm = toViewModel({
      status: {
        health: 'LOADED_NO_WORLD',
        farmName: '',
        timeOfDay: 0,
        playerCount: null,
        maxPlayers: 8,
      },
      healthText: '服务已启动，但世界尚未加载',
    })

    expect(vm.showReloadAction).toBe(true)
    expect(vm.playerCountText).toBe('未知')
    expect(vm.gameTime).toBe('—')
  })

  it('健康实例不给重新加载动作', () => {
    const vm = toViewModel({
      status: {
        health: 'HEALTHY',
        farmName: 'TestFarm',
        year: 3,
        season: 'fall',
        day: 12,
        timeOfDay: 1430,
        playerCount: 2,
        maxPlayers: 8,
        tps: 60,
      },
      healthText: '运行正常',
    })

    expect(vm.showReloadAction).toBe(false)
    expect(vm.playerCountText).toBe('2 / 8')
    expect(vm.gameTime).toBe('14:30')
    expect(vm.tps).toBe('60.0')
  })

  it('空输入不抛异常', () => {
    expect(() => toViewModel(null)).not.toThrow()
    expect(toViewModel(null).health).toBe('DOWN')
  })
})

describe('formatBytes', () => {
  it('小于 1KB 显示字节', () => {
    expect(formatBytes(512)).toBe('512 B')
  })

  it('换算到 KB / MB / GB', () => {
    expect(formatBytes(1024)).toBe('1.0 KB')
    expect(formatBytes(1024 * 1024)).toBe('1.0 MB')
    expect(formatBytes(1536 * 1024 * 1024)).toBe('1.5 GB')
  })

  it('无效值显示破折号', () => {
    expect(formatBytes(null)).toBe('—')
    expect(formatBytes(-1)).toBe('—')
  })
})

describe('formatTimestamp', () => {
  it('解析 ISO 时间', () => {
    const result = formatTimestamp('2026-10-22T10:30:00Z')
    // 只断言形状，避免依赖运行机器时区
    expect(result).toMatch(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/)
  })

  it('空值显示破折号', () => {
    expect(formatTimestamp('')).toBe('—')
    expect(formatTimestamp(null)).toBe('—')
  })

  it('无法解析时原样返回，不显示 Invalid Date', () => {
    expect(formatTimestamp('not-a-date')).toBe('not-a-date')
  })
})

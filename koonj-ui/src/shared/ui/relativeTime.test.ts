import { describe, expect, it } from 'vitest'
import { relativeTime } from './primitives'

describe('relativeTime', () => {
  const now = Date.parse('2026-12-07T12:00:00Z')
  it('describes recent and older timestamps', () => {
    expect(relativeTime('2026-12-07T11:59:40Z', now)).toBe('just now')
    expect(relativeTime('2026-12-07T11:55:00Z', now)).toBe('5 min ago')
    expect(relativeTime('2026-12-06T12:00:00Z', now)).toBe('yesterday')
    expect(relativeTime('2026-11-20T12:00:00Z', now)).toBe('2 wk ago')
  })
})

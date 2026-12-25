import { describe, expect, it } from 'vitest'
import { describeSchedule, fromCron, timeZones, toCron, zonedTime, type Schedule } from './schedule'

describe('schedule', () => {
  it.each<[Schedule, string, string]>([
    [{ kind: 'DAILY', time: '02:00' }, '0 0 2 * * *', 'Every day at 02:00'],
    [{ kind: 'WEEKLY', time: '18:30', days: ['MON', 'WED', 'SUN'] }, '0 30 18 * * MON,WED,SUN', 'Every Monday, Wednesday and Sunday at 18:30'],
    [{ kind: 'WEEKLY', time: '18:30', days: ['SAT'] }, '0 30 18 * * SAT', 'Every Saturday at 18:30'],
    [{ kind: 'MONTHLY', time: '00:05', day: '22' }, '0 5 0 22 * *', '22nd of every month at 00:05'],
    [{ kind: 'MONTHLY', time: '00:05', day: '12' }, '0 5 0 12 * *', '12th of every month at 00:05'],
    [{ kind: 'MONTHLY', time: '00:05', day: 'L' }, '0 5 0 L * *', 'Last day of every month at 00:05'],
    [{ kind: 'CUSTOM', cron: '0 */30 * * * *' }, '0 */30 * * * *', 'Cron 0 */30 * * * *'],
  ])('converts %o to cron and back', (schedule, cron, text) => {
    expect(toCron(schedule)).toBe(cron)
    expect(fromCron(cron)).toEqual(schedule)
    expect(describeSchedule(cron)).toBe(text)
  })

  it('orders the days of a week', () => {
    expect(toCron({ kind: 'WEEKLY', time: '02:00', days: ['SUN', 'TUE', 'MON'] })).toBe('0 0 2 * * MON,TUE,SUN')
  })

  it.each(['0 0 25 * * *', '0 60 2 * * *', '0 0 2 1 * MON', '0 0 2 * * MON-FRI', '0 0 2 0 * *', '30 0 2 * * *', '0 0 2 * * MOO', ''])('keeps %s as an expression', cron => {
    expect(fromCron(cron)).toEqual({ kind: 'CUSTOM', cron })
  })

  it('shows times in the zone of the policy', () => {
    expect(zonedTime('2026-07-01T01:00:00Z', 'Europe/London')).toContain('02:00')
    expect(zonedTime('2026-07-01T01:00:00Z', 'Unknown/Zone')).toContain('01:00')
    expect(timeZones('Unknown/Zone')).toContain('Unknown/Zone')
  })
})

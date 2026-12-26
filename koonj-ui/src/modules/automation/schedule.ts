/** The days in cron order, Monday first. */
export const weekdays = { MON: 'Monday', TUE: 'Tuesday', WED: 'Wednesday', THU: 'Thursday', FRI: 'Friday', SAT: 'Saturday', SUN: 'Sunday' } as const
export type Weekday = keyof typeof weekdays
const weekdayNames = Object.keys(weekdays) as Weekday[]
export const lastDay = 'L'

export type Schedule =
  | { kind: 'DAILY'; time: string }
  | { kind: 'WEEKLY'; time: string; days: Weekday[] }
  /** The day is 1 to 31, or `L` for the last one. */
  | { kind: 'MONTHLY'; time: string; day: string }
  | { kind: 'CUSTOM'; cron: string }

export function toCron(schedule: Schedule) {
  if (schedule.kind === 'CUSTOM') return schedule.cron.trim()
  const [hour, minute] = schedule.time.split(':').map(Number)
  const days = schedule.kind === 'WEEKLY' ? weekdayNames.filter(day => schedule.days.includes(day)).join(',') : '*'
  return `0 ${minute} ${hour} ${schedule.kind === 'MONTHLY' ? schedule.day : '*'} * ${days}`
}

/** Reads back what `toCron` writes. Anything else stays a cron expression. */
export function fromCron(cron: string): Schedule {
  const match = /^0 (\d{1,2}) (\d{1,2}) (\*|L|\d{1,2}) \* (\*|[A-Z,]+)$/.exec(cron.trim())
  if (!match || Number(match[1]) > 59 || Number(match[2]) > 23) return { kind: 'CUSTOM', cron }
  const time = `${match[2].padStart(2, '0')}:${match[1].padStart(2, '0')}`
  const [, , , day, names] = match
  if (names === '*') {
    if (day === '*') return { kind: 'DAILY', time }
    return day === lastDay || (Number(day) >= 1 && Number(day) <= 31) ? { kind: 'MONTHLY', time, day } : { kind: 'CUSTOM', cron }
  }
  const days = names.split(',')
  return day === '*' && days.every((name): name is Weekday => name in weekdays) ? { kind: 'WEEKLY', time, days } : { kind: 'CUSTOM', cron }
}

const ordinal = (day: number) => day + (day % 100 >= 11 && day % 100 <= 13 ? 'th' : ['th', 'st', 'nd', 'rd'][day % 10] ?? 'th')

export function describeSchedule(cron: string) {
  const schedule = fromCron(cron)
  switch (schedule.kind) {
    case 'DAILY': return `Every day at ${schedule.time}`
    case 'WEEKLY': return schedule.days.length === 7 ? `Every day at ${schedule.time}`
      : `Every ${schedule.days.map(day => weekdays[day]).join(', ').replace(/, ([^,]*)$/, ' and $1')} at ${schedule.time}`
    case 'MONTHLY': return `${schedule.day === lastDay ? 'Last day' : ordinal(Number(schedule.day))} of every month at ${schedule.time}`
    default: return `Cron ${cron}`
  }
}

export const localZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'

/** Every zone the browser knows, with the chosen one even if it does not. */
export function timeZones(selected: string) {
  return [...new Set([selected, 'UTC', ...Intl.supportedValuesOf('timeZone')])].sort()
}

/** A time as the clock shows it in a policy's zone. */
export function zonedTime(value: string, zone: string) {
  const options = { weekday: 'short', day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' } as const
  try {
    return new Intl.DateTimeFormat('en-GB', { ...options, timeZone: zone, timeZoneName: 'short' }).format(new Date(value))
  } catch {
    // The server can know zones that this browser does not.
    return new Intl.DateTimeFormat('en-GB', { ...options, timeZone: 'UTC', timeZoneName: 'short' }).format(new Date(value))
  }
}

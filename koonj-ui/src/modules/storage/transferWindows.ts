import type { DayOfWeek, TransferLimitsDTO, TransferWindowDTO } from '../../api/types'
import { weekdays, zonedTime, type Weekday } from '../automation/schedule'

export const megabyte = 1_000_000
export const maxWindows = 20
export const dayNames = Object.keys(weekdays) as Weekday[]
export const dayOf = (day: Weekday) => weekdays[day].toUpperCase() as DayOfWeek

export const businessHours: TransferWindowDTO = {
  days: dayNames.slice(0, 5).map(dayOf), start: '09:00', end: '18:00', mode: 'LIMIT', maxFiles: 4, maxBytesPerSecond: 50 * megabyte,
}

/** The server sends seconds, which a time input would show. */
export const editable = (window: TransferWindowDTO): TransferWindowDTO => ({ ...window, start: window.start.slice(0, 5), end: window.end.slice(0, 5) })

/** Drops the limits that a blocking window does not use. */
export const cleaned = (window: TransferWindowDTO): TransferWindowDTO =>
  window.mode === 'BLOCK' ? { ...window, maxFiles: null, maxBytesPerSecond: null } : window

export function describeCurrent({ current, zone }: TransferLimitsDTO) {
  const until = current.until ? ' until ' + zonedTime(current.until, zone) : ''
  if (current.blocked) return { tone: 'yellow', label: 'Transfers blocked' + until } as const
  const limits = [current.maxBytesPerSecond !== null && `${current.maxBytesPerSecond / megabyte} MB/s`,
    current.maxFiles !== null && `${current.maxFiles} ${current.maxFiles === 1 ? 'file' : 'files'} at once`].filter(Boolean)
  if (limits.length) return { tone: 'blue', label: `Limited to ${limits.join(' and ')}${until}` } as const
  return { tone: 'green', label: 'Full speed' + until } as const
}

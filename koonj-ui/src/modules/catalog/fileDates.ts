import type { TemperaturePolicy } from '../../api/services/managementService'
import type { FileMetadataDTO } from '../../api/types'

const millisecondsPerDay = 86_400_000
const defaultTemperaturePolicy: TemperaturePolicy = { hotDays: 15, coldDays: 30 }

/** The later of a file's last change and last read. Files without a modified date have no age. */
export function lastActivity(file?: Pick<FileMetadataDTO, 'lastModifiedAt' | 'lastAccessedAt'>) {
  if (!file?.lastModifiedAt || !file.lastAccessedAt) return file?.lastModifiedAt
  return Date.parse(file.lastAccessedAt) > Date.parse(file.lastModifiedAt) ? file.lastAccessedAt : file.lastModifiedAt
}

export function temperatureOf(active?: string | null, policy = defaultTemperaturePolicy, now = Date.now()) {
  const time = Date.parse(active ?? '')
  if (!Number.isFinite(time)) return undefined
  const age = (now - time) / millisecondsPerDay
  return age < policy.hotDays ? 'HOT' : age < policy.coldDays ? 'WARM' : 'COLD'
}

export function fileAge(created?: string | null, modified?: string | null, now = Date.now()) {
  const creationTime = Date.parse(created ?? '')
  const fromCreation = Number.isFinite(creationTime) && creationTime <= now
  const time = fromCreation ? creationTime : Date.parse(modified ?? '')
  if (!Number.isFinite(time) || time > now) return undefined
  const days = Math.floor((now - time) / millisecondsPerDay)
  const [value, unit] = days >= 365 ? [Math.floor(days / 365), 'year'] : days >= 30 ? [Math.floor(days / 30), 'month'] : [days, 'day']
  const age = value ? `${value} ${unit}${value === 1 ? '' : 's'}` : 'Less than a day'
  return fromCreation ? age : `${age} since last modified`
}

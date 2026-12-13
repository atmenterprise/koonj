import { fileCategories, sizeBands, type AccessTimesDTO, type AgeBucketDTO, type FileActivity, type FileCategory, type InsightFilesParams, type InsightsRows,
  type InsightTotals, type SizeBand } from '../../api/types'
import type { IconName } from '../../shared/ui/primitives'

export const defaultStaleDays = 180
export const staleChoices = { 90: '90 days', 180: '180 days', 365: '1 year' } as const
export const rowChoices: Record<InsightsRows, string> = { TYPE: 'Type', SIZE: 'Size', LOCATION: 'Location' }
export const basisChoices: Record<FileActivity, string> = { ACTIVITY: 'Age by last activity', MODIFIED: 'Age by last modified' }
export type Measure = 'bytes' | 'files'

export const categories: Record<FileCategory, { label: string; icon: IconName }> = {
  VIDEO: { label: 'Video', icon: 'fileVideo' },
  IMAGE: { label: 'Images', icon: 'fileImage' },
  AUDIO: { label: 'Audio', icon: 'fileAudio' },
  ARCHIVE: { label: 'Compressed', icon: 'fileArchive' },
  DATA: { label: 'Data', icon: 'fileSpreadsheet' },
  DOCUMENT: { label: 'Documents', icon: 'fileText' },
  CODE: { label: 'Code', icon: 'fileCode' },
  OTHER: { label: 'Other', icon: 'file' },
}
export const sizeLabels: Record<SizeBand, string> = {
  UNDER_1_MB: 'Under 1 MB', UNDER_100_MB: '1–100 MB', UNDER_1_GB: '100 MB–1 GB', UNDER_10_GB: '1–10 GB', OVER_10_GB: 'Over 10 GB',
}

/** The page's state. It lives in the query string so that a view can be shared. */
export interface InsightsView {
  source?: string
  staleDays: number
  basis: FileActivity
  rows: InsightsRows
  measure: Measure
  /** The quick win or heatmap cell whose files are listed. Without one, every stale file is. */
  selection?: { category?: FileCategory; size?: SizeBand; location?: string; minAgeDays: number; maxAgeDays?: number }
}

const oneOf = <T extends string>(value: string | null, options: readonly T[]) => options.find(option => option === value)
function days(value: string | null, minimum: number) {
  const number = value && /^\d{1,5}$/.test(value) ? Number(value) : NaN
  return number >= minimum && number <= 36_500 ? number : undefined
}

export function readView(query: string): InsightsView {
  const params = new URLSearchParams(query)
  const minAgeDays = days(params.get('min'), 0)
  return {
    source: params.get('source') || undefined,
    staleDays: days(params.get('stale'), 1) ?? defaultStaleDays,
    basis: oneOf(params.get('basis'), ['ACTIVITY', 'MODIFIED'] as const) ?? 'ACTIVITY',
    rows: oneOf(params.get('rows'), ['TYPE', 'SIZE', 'LOCATION'] as const) ?? 'TYPE',
    measure: oneOf(params.get('measure'), ['bytes', 'files'] as const) ?? 'bytes',
    selection: minAgeDays === undefined ? undefined : {
      category: oneOf(params.get('type'), fileCategories), size: oneOf(params.get('size'), sizeBands),
      location: params.get('location') || undefined, minAgeDays, maxAgeDays: days(params.get('max'), 1),
    },
  }
}

export function viewHref({ source, staleDays, basis, rows, measure, selection }: InsightsView) {
  const params = new URLSearchParams()
  if (source) params.set('source', source)
  if (staleDays !== defaultStaleDays) params.set('stale', String(staleDays))
  if (basis !== 'ACTIVITY') params.set('basis', basis)
  if (rows !== 'TYPE') params.set('rows', rows)
  if (measure !== 'bytes') params.set('measure', measure)
  if (selection) {
    if (selection.category) params.set('type', selection.category)
    if (selection.size) params.set('size', selection.size)
    if (selection.location) params.set('location', selection.location)
    params.set('min', String(selection.minAgeDays))
    if (selection.maxAgeDays !== undefined) params.set('max', String(selection.maxAgeDays))
  }
  const query = params.toString()
  return '/insights' + (query && '?' + query)
}

export function fileParams({ source, staleDays, basis, selection }: InsightsView): InsightFilesParams {
  if (!selection) return { connectionId: source, minAgeDays: staleDays, basis }
  return { connectionId: selection.location ?? source, category: selection.category, sizeBand: selection.size,
    minAgeDays: selection.minAgeDays, maxAgeDays: selection.maxAgeDays, basis }
}

export function cellSelection(rows: InsightsRows, key: string, bucket: AgeBucketDTO): InsightsView['selection'] {
  return {
    ...(rows === 'TYPE' ? { category: key as FileCategory } : rows === 'SIZE' ? { size: key as SizeBand } : { location: key }),
    minAgeDays: bucket.minDays, maxAgeDays: bucket.maxDays ?? undefined,
  }
}

export function isSelected(selection: InsightsView['selection'], cell: InsightsView['selection']) {
  return !!selection && !!cell && selection.category === cell.category && selection.size === cell.size
    && selection.location === cell.location && selection.minAgeDays === cell.minAgeDays && selection.maxAgeDays === cell.maxAgeDays
}

/** "Untouched" claims that nobody read the files either, so it needs access times. */
export const staleWord = (accessTimedFiles = 0) => accessTimedFiles ? 'untouched' : 'not modified'

/** Why a source's access times may hide stale files or report ones in use, or undefined when they look usable. */
export function accessWarning({ name, status, bulkReadOn }: AccessTimesDTO) {
  const day = bulkReadOn && new Date(bulkReadOn).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' })
  switch (status) {
    case 'BULK_READ': return `Nearly every file on ${name} was read around ${day}, probably by a backup or virus scan. Stale files there may look active.`
    case 'NOT_UPDATED': return `No file on ${name} was read in the last 30 days. Its mount may not record reads (noatime), so files in use may look stale.`
    case 'NOT_REPORTED': return `${name} has no access times, so its files are aged by modified date. Scan it again if it was last scanned before Koonj recorded them.`
    default: return undefined
  }
}

const age = (value: number) => value % 365 === 0 ? `${value / 365}y` : `${value}d`
export function ageLabel(minDays: number, maxDays?: number | null) {
  if (maxDays === undefined || maxDays === null) return minDays ? `Over ${age(minDays)}` : 'Any age'
  return minDays ? `${age(minDays)}–${age(maxDays)}` : `Under ${age(maxDays)}`
}

export const heatSteps = 5
/** A colour step from 1 to 5, or 0 for an empty cell. The square root keeps small cells visible beside a dominant one. */
export function heatStep(value: number, largest: number) {
  return value > 0 && largest > 0 ? Math.max(1, Math.ceil(Math.sqrt(value / largest) * heatSteps)) : 0
}

export const measureOf = (totals: InsightTotals, measure: Measure) => measure === 'bytes' ? totals.sizeBytes : totals.fileCount

import { expect, it } from 'vitest'
import { accessWarning, ageLabel, archiveNotes, cellSelection, fileParams, heatStep, axisTop, folderTrail, isArchivable, isSelected, readView, trendChange, viewHref, type InsightsView } from './insightsView'

it('keeps the whole view in the address and leaves defaults out', () => {
  const view: InsightsView = { source: 'nas', folder: 'shoots/50% & more', staleDays: 90, basis: 'MODIFIED', rows: 'SIZE', measure: 'files',
    selection: { category: undefined, size: 'OVER_10_GB', location: undefined, minAgeDays: 0, maxAgeDays: 15 } }
  expect(readView(viewHref(view).split('?')[1])).toEqual(view)
  expect(viewHref(readView(''))).toBe('/insights')
})

it('ignores values in the address that the API would reject', () => {
  // A folder only means something within a source.
  expect(readView('folder=shoots&stale=0&basis=x&rows=FOLDER&measure=x&min=abc&type=VIDEO')).toEqual(
    { source: undefined, folder: undefined, staleDays: 180, basis: 'ACTIVITY', rows: 'TYPE', measure: 'bytes', selection: undefined })
  expect(readView('min=90&type=NOPE&max=99999').selection).toEqual(
    { category: undefined, size: undefined, location: undefined, minAgeDays: 90, maxAgeDays: undefined })
})

it('lists stale files by default and the files of the selected cell otherwise', () => {
  const view = readView('source=nas&stale=365')
  expect(fileParams(view)).toEqual({ connectionId: 'nas', minAgeDays: 365, basis: 'ACTIVITY' })
  const bucket = { minDays: 180, maxDays: null, temperature: 'COLD' } as const
  const selection = cellSelection('LOCATION', 'usb', bucket)
  expect(fileParams({ ...view, selection })).toMatchObject({ connectionId: 'usb', minAgeDays: 180, maxAgeDays: undefined })
  expect(isSelected(readView(viewHref({ ...view, selection }).split('?')[1]).selection, selection)).toBe(true)
  expect(isSelected(selection, cellSelection('TYPE', 'VIDEO', bucket))).toBe(false)
})

it('keeps the open folder when a cell is selected', () => {
  const view = readView('source=nas&folder=shoots/2021')
  expect(fileParams(view)).toEqual({ connectionId: 'nas', folder: 'shoots/2021', minAgeDays: 180, basis: 'ACTIVITY' })
  expect(fileParams({ ...view, selection: { category: 'VIDEO', minAgeDays: 365 } })).toMatchObject({ folder: 'shoots/2021', category: 'VIDEO' })
  expect(folderTrail('shoots/2021')).toEqual([{ name: 'shoots', path: 'shoots' }, { name: '2021', path: 'shoots/2021' }])
  expect(folderTrail(undefined)).toEqual([])
})

it('describes a trend once there are two days to compare', () => {
  const point = (day: string, sizeBytes: number) => ({ day, source: { fileCount: 9, sizeBytes: 9e12 }, stale: { fileCount: 1, sizeBytes } })
  expect(trendChange([point('2026-11-01', 5e12)])).toBeUndefined()
  expect(trendChange([point('2026-11-01', 5e12), point('2026-11-02', 2e12)])).toBe('Down 3 TB since 01 Nov 2026')
  expect(trendChange([point('2026-11-01', 5e12), point('2026-11-02', 5e12)])).toBe('Unchanged since 01 Nov 2026')
  expect([0, 1, 1.1e12, 3e12, 5e12, 6e12].map(axisTop)).toEqual([1, 1, 2e12, 5e12, 5e12, 1e13])
})

it('warns only about access times that would mislead', () => {
  const source = { connectionId: 'nas', name: 'NAS', bulkReadOn: null }
  expect(accessWarning({ ...source, status: 'RECORDED' })).toBeUndefined()
  expect(accessWarning({ ...source, status: 'NOT_REPORTED' })).toContain('NAS has no access times')
  expect(accessWarning({ ...source, status: 'NOT_UPDATED' })).toContain('noatime')
  expect(accessWarning({ ...source, status: 'BULK_READ', bulkReadOn: '2026-11-20' })).toContain('around 20 Nov 2026')
})

it('offers to archive old files only', () => {
  expect(isArchivable(readView(''))).toBe(true)
  expect(isArchivable(readView('type=VIDEO&min=90&max=180'))).toBe(true)
  expect(isArchivable(readView('type=VIDEO&min=0&max=15'))).toBe(false)
})

it('explains what an archive job leaves behind', () => {
  const none = { fileCount: 0, sizeBytes: 0 }
  const batch = { fileCount: 1000, sizeBytes: 9e11 }
  const capped = archiveNotes({ connectionId: 'nas', name: 'NAS', matching: { fileCount: 2140, sizeBytes: 1.1e12 }, batch,
    blocked: { fileCount: 1, sizeBytes: 1e9 } }, 'PURGE').join(' ')
  expect(capped).toContain('1,000 files of 2,140')
  expect(capped).toContain('1 file (1 GB) left out')
  expect(capped).toContain('frees up to 900 GB')
  const whole = archiveNotes({ connectionId: 'nas', name: 'NAS', matching: batch, batch, blocked: none }, 'COPY')
  expect(whole).toEqual(['Files used since the last scan are skipped.', 'Copy keeps the originals, so it frees no space.'])
})

it('labels age ranges', () => {
  expect([ageLabel(0, 15), ageLabel(90, 180), ageLabel(180, 365), ageLabel(365, null), ageLabel(0)])
    .toEqual(['Under 15d', '90d–180d', '180d–1y', 'Over 1y', 'Any age'])
})

it('keeps small cells visible and reserves the top step for the largest', () => {
  expect([heatStep(0, 100), heatStep(0.01, 100), heatStep(25, 100), heatStep(100, 100), heatStep(0, 0)]).toEqual([0, 1, 3, 5, 0])
})

import { expect, it } from 'vitest'
import { accessWarning, ageLabel, cellSelection, fileParams, heatStep, isSelected, readView, viewHref, type InsightsView } from './insightsView'

it('keeps the whole view in the address and leaves defaults out', () => {
  const view: InsightsView = { source: 'nas', staleDays: 90, basis: 'MODIFIED', rows: 'SIZE', measure: 'files',
    selection: { category: undefined, size: 'OVER_10_GB', location: undefined, minAgeDays: 0, maxAgeDays: 15 } }
  expect(readView(viewHref(view).split('?')[1])).toEqual(view)
  expect(viewHref(readView(''))).toBe('/insights')
})

it('ignores values in the address that the API would reject', () => {
  expect(readView('stale=0&basis=x&rows=FOLDER&measure=x&min=abc&type=VIDEO')).toEqual(
    { source: undefined, staleDays: 180, basis: 'ACTIVITY', rows: 'TYPE', measure: 'bytes', selection: undefined })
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

it('warns only about access times that would mislead', () => {
  const source = { connectionId: 'nas', name: 'NAS', bulkReadOn: null }
  expect(accessWarning({ ...source, status: 'RECORDED' })).toBeUndefined()
  expect(accessWarning({ ...source, status: 'NOT_REPORTED' })).toContain('NAS has no access times')
  expect(accessWarning({ ...source, status: 'NOT_UPDATED' })).toContain('noatime')
  expect(accessWarning({ ...source, status: 'BULK_READ', bulkReadOn: '2026-11-20' })).toContain('around 20 Nov 2026')
})

it('labels age ranges', () => {
  expect([ageLabel(0, 15), ageLabel(90, 180), ageLabel(180, 365), ageLabel(365, null), ageLabel(0)])
    .toEqual(['Under 15d', '90d–180d', '180d–1y', 'Over 1y', 'Any age'])
})

it('keeps small cells visible and reserves the top step for the largest', () => {
  expect([heatStep(0, 100), heatStep(0.01, 100), heatStep(25, 100), heatStep(100, 100), heatStep(0, 0)]).toEqual([0, 1, 3, 5, 0])
})

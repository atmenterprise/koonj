import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { queuedLabel } from '../../api/mappers'
import type { TransferLimitsDTO } from '../../api/types'
import { ActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { WorkspacePermissions } from '../../auth/WorkspacePermissions'
import { TransferLimits } from './TransferLimits'
import { businessHours, cleaned, describeCurrent, editable } from './transferWindows'

const limits: TransferLimitsDTO = { connectionId: 'nas', zone: 'Europe/London',
  windows: [{ ...businessHours, start: '09:00:00', end: '18:00:00' }, { ...businessHours, mode: 'BLOCK', start: '22:00:00', end: '06:00:00' }],
  current: { blocked: false, maxFiles: 4, maxBytesPerSecond: 50_000_000, until: '2026-07-01T17:00:00Z' } }

describe('transfer windows', () => {
  it('describes what applies now in the zone of the schedule', () => {
    expect(describeCurrent(limits).label).toMatch(/^Limited to 50 MB\/s and 4 files at once until .*18:00/)
    expect(describeCurrent({ ...limits, current: { ...limits.current, blocked: true } }).label).toMatch(/^Transfers blocked until .*18:00/)
    expect(describeCurrent({ ...limits, current: { blocked: false, maxFiles: null, maxBytesPerSecond: null, until: null } }).label).toBe('Full speed')
  })

  it('edits minutes and drops limits from blocking windows', () => {
    expect(editable(limits.windows[0])).toEqual(businessHours)
    expect(cleaned({ ...businessHours, mode: 'BLOCK' })).toMatchObject({ maxFiles: null, maxBytesPerSecond: null })
    expect(cleaned(businessHours)).toEqual(businessHours)
  })

  it('shows each window with the fields of its mode', () => {
    const cache = new QueryClient()
    cache.setQueryData(['permissions', 'me'], ['STORAGE_MANAGE'])
    const html = renderToStaticMarkup(<QueryClientProvider client={cache}><ActivityNotifications><WorkspacePermissions>
      <TransferLimits connection={{ id: 'nas', name: 'Studio NAS' }} limits={limits} onClose={() => {}} />
    </WorkspacePermissions></ActivityNotifications></QueryClientProvider>)
    expect(html).toContain('Transfer windows for Studio NAS')
    expect(html.match(/Files at once/g)).toHaveLength(1)
    expect(html.match(/On the next day/g)).toHaveLength(1)
    expect(html).toContain('value="09:00"')
  })

  it('says how long a held job waits', () => {
    const now = new Date(2026, 6, 1, 10)
    expect(queuedLabel({}, now)).toBe('Queued')
    expect(queuedLabel({ heldUntil: new Date(2026, 6, 1, 18).toISOString() }, now)).toBe('Waiting until 18:00')
    expect(queuedLabel({ heldUntil: new Date(2026, 6, 2, 6).toISOString() }, now)).toMatch(/^Waiting until Thu.*06:00$/)
    expect(queuedLabel({ heldUntil: new Date(2026, 6, 1, 9).toISOString() }, now)).toBe('Waiting for storage')
  })
})

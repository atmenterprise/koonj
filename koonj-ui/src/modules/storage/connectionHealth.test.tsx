import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { healthPollingInterval } from '../../api/hooks/queries'
import type { Permission } from '../../api/services/permissionService'
import type { ConnectionHealthState, ConnectionHealthStatusDTO } from '../../api/types'
import { WorkspacePermissions } from '../../auth/WorkspacePermissions'
import { ActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { ConnectionProblemBanner } from './ConnectionHealthWatcher'
import { connectionBadge, healthNotices } from './connectionHealth'

const roles = {
  admin: ['CATALOG_VIEW', 'CATALOG_OPERATE', 'STORAGE_VIEW', 'STORAGE_MANAGE'],
  operator: ['CATALOG_VIEW', 'CATALOG_OPERATE', 'STORAGE_VIEW'],
  viewer: ['CATALOG_VIEW'],
} satisfies Record<string, Permission[]>
const as = (role: keyof typeof roles) => (permission: Permission) => (roles[role] as Permission[]).includes(permission)
const status = (id: string, state: ConnectionHealthState, extra: Partial<ConnectionHealthStatusDTO> = {}): ConnectionHealthStatusDTO => ({
  connectionId: id, name: id, state, message: 'Storage root is not available', checkedAt: '2026-12-25T10:00:00Z',
  offlineSince: null, emptySince: null, lastScanAt: '2026-12-20T10:00:00Z', scanning: false, ...extra })

describe('connection health', () => {
  it('offers only the actions each role can take', () => {
    const actions = (role: keyof typeof roles, state: ConnectionHealthState) =>
      healthNotices([status('nas', state)], new Map(), as(role))[0].actions
    expect(actions('admin', 'OFFLINE')).toEqual(['fix', 'rescan'])
    expect(actions('admin', 'EMPTY')).toEqual(['fix', 'rescan', 'clear'])
    expect(actions('operator', 'OFFLINE')).toEqual(['rescan'])
    expect(actions('viewer', 'EMPTY')).toEqual([])
  })

  it('says why, how old the catalog is, and who can help', () => {
    const [admin] = healthNotices([status('nas', 'OFFLINE')], new Map(), as('admin'))
    expect(admin).toMatchObject({ title: 'nas is not reachable', persistent: true, tone: 'error' })
    expect(admin.detail).toContain('Storage root is not available')
    expect(admin.detail).toContain('The catalog shows files as of')
    expect(admin.detail).not.toContain('Ask an administrator')
    const [viewer] = healthNotices([status('nas', 'OFFLINE', { message: null })], new Map(), as('viewer'))
    expect(viewer.detail).toContain('Ask an administrator')
  })

  it('stays quiet about healthy and unchecked connections, and reports a recovery once', () => {
    expect(healthNotices([status('a', 'ONLINE'), status('b', 'UNCHECKED')], new Map(), as('admin'))).toEqual([])
    const back = [status('a', 'ONLINE', { scanning: true })]
    expect(healthNotices(back, new Map([['a', 'OFFLINE']]), as('admin')))
      .toMatchObject([{ tone: 'success', title: 'a is back online', detail: 'Koonj is updating its catalog.', actions: [] }])
    expect(healthNotices(back, new Map([['a', 'ONLINE']]), as('admin'))).toEqual([])
  })

  it('combines more than three problems', () => {
    const problems = ['a', 'b', 'c', 'd'].map(id => status(id, 'OFFLINE'))
    expect(healthNotices(problems.slice(1), new Map(), as('admin'))).toHaveLength(3)
    expect(healthNotices(problems, new Map(), as('admin'))).toMatchObject([
      { title: '4 connections need attention', detail: 'a, b, c, d', actions: ['review'] }])
    expect(healthNotices(problems, new Map(), as('viewer'))[0].actions).toEqual([])
  })

  it('shows reachability instead of the saved setting once it is known', () => {
    expect(connectionBadge(true).label).toBe('Active')
    expect(connectionBadge(true, 'OFFLINE')).toEqual({ label: 'Offline', tone: 'red' })
    expect(connectionBadge(false, 'ONLINE').label).toBe('Inactive')
  })

  it('polls quickly only while something is likely to change', () => {
    expect(healthPollingInterval([status('a', 'ONLINE')], 1000, 2000)).toBe(3000)
    expect(healthPollingInterval([status('a', 'ONLINE', { scanning: true })], 0, 60_000)).toBe(5000)
    expect(healthPollingInterval([status('a', 'ONLINE'), status('b', 'OFFLINE')], 0, 60_000)).toBe(15_000)
    expect(healthPollingInterval([status('a', 'ONLINE')], 0, 60_000)).toBe(60_000)
  })

  it('warns above the files of an offline location', () => {
    const render = (state: ConnectionHealthState) => {
      const cache = new QueryClient()
      cache.setQueryData(['permissions', 'me'], roles.admin)
      return renderToStaticMarkup(<QueryClientProvider client={cache}><ActivityNotifications><WorkspacePermissions>
        <ConnectionProblemBanner status={status('nas', state)} navigate={() => {}} />
      </WorkspacePermissions></ActivityNotifications></QueryClientProvider>)
    }
    expect(render('OFFLINE')).toContain('Fix connection')
    expect(render('OFFLINE')).not.toContain('Clear catalog')
    expect(render('ONLINE')).toBe('')
  })
})

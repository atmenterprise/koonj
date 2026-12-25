import type { Permission } from '../../api/services/permissionService'
import type { ConnectionHealthState, ConnectionHealthStatusDTO } from '../../api/types'
import type { ActivityMessage } from '../../shared/notifications/activity'
import { date } from '../../shared/ui/primitives'

export type HealthAction = 'fix' | 'rescan' | 'clear' | 'review'
export type HealthNotice = Omit<ActivityMessage, 'actions' | 'key'> & { key: string; connectionId?: string; actions: HealthAction[] }

export const healthActionLabels: Record<HealthAction, string> = {
  fix: 'Fix connection', rescan: 'Re-scan', clear: 'Clear catalog', review: 'Review connections',
}

/** More problems than this are reported in one notification. */
const separateNotices = 3
export const summaryKey = 'connections'
export const noticeKey = (connectionId: string) => 'connection:' + connectionId

export const hasProblem = (status?: { state: ConnectionHealthState }) => status?.state === 'OFFLINE' || status?.state === 'EMPTY'

/** What this person can do about a connection that is offline or empty. */
export function problemActions(status: ConnectionHealthStatusDTO, can: (permission: Permission) => boolean): HealthAction[] {
  const scan = can('CATALOG_OPERATE') || can('STORAGE_MANAGE')
  return [
    ...(can('STORAGE_MANAGE') ? ['fix' as const] : []),
    ...(scan ? ['rescan' as const] : []),
    ...(scan && status.state === 'EMPTY' ? ['clear' as const] : []),
  ]
}

export function problemText(status: ConnectionHealthStatusDTO, can: (permission: Permission) => boolean) {
  const empty = status.state === 'EMPTY'
  return {
    title: empty ? `${status.name} looks empty` : `${status.name} is not reachable`,
    detail: [
      empty ? 'The storage lists no files, so its catalog was kept. Check that it is mounted.' : status.message,
      status.lastScanAt && `The catalog shows files as of ${date(status.lastScanAt)}.`,
      !can('STORAGE_MANAGE') && 'Ask an administrator to fix the connection.',
    ].filter(Boolean).join('\n'),
  }
}

/** The notifications to show for the project's connections, given the previous states by connection ID. */
export function healthNotices(statuses: ConnectionHealthStatusDTO[], previous: ReadonlyMap<string, ConnectionHealthState>,
  can: (permission: Permission) => boolean): HealthNotice[] {
  const problems = statuses.filter(hasProblem)
  const recovered = statuses.filter(status => status.state === 'ONLINE' && hasProblem({ state: previous.get(status.connectionId) ?? 'ONLINE' }))
  const notices: HealthNotice[] = problems.length > separateNotices
    ? [{ key: summaryKey, tone: 'error', title: `${problems.length} connections need attention`, persistent: true,
        detail: problems.map(status => status.name).join(', '),
        actions: can('STORAGE_MANAGE') || can('STORAGE_VIEW') ? ['review'] : [] }]
    : problems.map(status => ({ key: noticeKey(status.connectionId), connectionId: status.connectionId, tone: 'error' as const,
        persistent: true, ...problemText(status, can), actions: problemActions(status, can) }))
  return [...notices, ...recovered.map(status => ({ key: noticeKey(status.connectionId), connectionId: status.connectionId,
    tone: 'success' as const, title: `${status.name} is back online`,
    detail: status.scanning ? 'Koonj is updating its catalog.' : undefined, actions: [] }))]
}

/** The status badge of a registered connection: reachability when it is known, otherwise the saved setting. */
export function connectionBadge(active: boolean, state?: ConnectionHealthState) {
  if (!active) return { label: 'Inactive', tone: 'neutral' } as const
  switch (state) {
    case 'ONLINE': return { label: 'Online', tone: 'green' } as const
    case 'OFFLINE': return { label: 'Offline', tone: 'red' } as const
    case 'EMPTY': return { label: 'Empty', tone: 'yellow' } as const
    default: return { label: 'Active', tone: 'neutral' } as const
  }
}

import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { useScanMutation } from '../../api/hooks/mutations'
import { queryKeys, useConnectionCheck, useConnectionHealth } from '../../api/hooks/queries'
import type { ConnectionHealthState, ConnectionHealthStatusDTO } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { useActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { Dialog, type Navigate } from '../../shared/ui/feedback'
import { Button, Icon } from '../../shared/ui/primitives'
import { hasProblem, healthActionLabels, healthNotices, noticeKey, problemActions, problemText, summaryKey, type HealthAction } from './connectionHealth'

type ConnectionName = Pick<ConnectionHealthStatusDTO, 'connectionId' | 'name'>

function ClearCatalogDialog({ connection, onClose }: { connection: ConnectionName; onClose: () => void }) {
  const scan = useScanMutation()
  return <Dialog title="Clear catalog" onClose={() => { if (!scan.isPending) onClose() }}>
    <div className="dialog-body">
      <p>Remove every catalog entry of {connection.name}, including its links to archived files?</p>
      <p>Only do this if the storage really is empty. If it is just not mounted, fix the connection instead.</p>
    </div>
    <div className="dialog-footer">
      <Button disabled={scan.isPending} onClick={onClose}>Cancel</Button>
      <Button variant="danger" disabled={scan.isPending}
        onClick={() => scan.mutate({ id: connection.connectionId, acceptEmpty: true }, { onSettled: onClose })}>
        {scan.isPending ? 'Submitting…' : 'Clear catalog'}</Button>
    </div>
  </Dialog>
}

function useHealthActions(navigate: Navigate) {
  const { can } = usePermissions()
  const scan = useScanMutation()
  const [clearing, setClearing] = useState<ConnectionName>()
  function run(action: HealthAction, connection?: ConnectionName) {
    if (action === 'review') navigate(can('STORAGE_MANAGE') ? '/management' : '/storage')
    else if (!connection) return
    else if (action === 'fix') navigate('/management?' + new URLSearchParams({ edit: connection.connectionId }))
    else if (action === 'rescan') scan.mutate(connection.connectionId)
    else setClearing(connection)
  }
  return { run, scanning: scan.isPending,
    dialog: clearing && <ClearCatalogDialog connection={clearing} onClose={() => setClearing(undefined)} /> }
}

/** Checks the project's connections when it is opened, reports problems, and refreshes the catalog after scans. */
export function ConnectionHealthWatcher({ navigate }: { navigate: Navigate }) {
  const { can } = usePermissions()
  const client = useQueryClient()
  const allowed = can('CATALOG_VIEW') || can('STORAGE_VIEW')
  const check = useConnectionCheck(allowed)
  const health = useConnectionHealth(allowed)
  const { notify, retract } = useActivityNotifications()
  const { run, dialog } = useHealthActions(navigate)
  const states = useRef(new Map<string, ConnectionHealthState>())
  const scans = useRef<Map<string, string> | undefined>(undefined)
  const latest = useRef({ can, run })
  useEffect(() => { latest.current = { can, run } })
  const checkedAfter = check.data?.checkedAfter

  useEffect(() => {
    if (!health.data || !checkedAfter) return
    // Results from before this check may describe an outage that has ended.
    const current = health.data.filter(status => status.checkedAt && Date.parse(status.checkedAt) >= Date.parse(checkedAfter))
    const notices = healthNotices(current, states.current, latest.current.can)
    const shown = new Set(notices.map(notice => notice.key))
    for (const key of [summaryKey, ...[...states.current].filter(([, state]) => hasProblem({ state })).map(([id]) => noticeKey(id))]) {
      if (!shown.has(key)) retract(key)
    }
    for (const { actions, connectionId, ...notice } of notices) {
      const connection = current.find(status => status.connectionId === connectionId)
      notify({ ...notice, actions: actions.map(action => ({ label: healthActionLabels[action],
        // The problem stays on screen until a scan shows that it is solved.
        keepOpen: action === 'rescan', run: () => latest.current.run(action, connection) })) })
    }
    states.current = new Map(current.map(status => [status.connectionId, status.state]))
  }, [health.data, checkedAfter, notify, retract])

  useEffect(() => {
    if (!health.data) return
    const next = new Map(health.data.map(status => [status.connectionId, `${status.lastScanAt}`]))
    const previous = scans.current
    scans.current = next
    if (previous && [...next].some(([id, at]) => previous.has(id) && previous.get(id) !== at)) {
      void client.invalidateQueries({ queryKey: queryKeys.files })
    }
  }, [health.data, client])

  const scanning = health.data?.filter(status => status.scanning).map(status => status.connectionId).join() ?? ''
  // Automatic scans start on the server, so the activity list has to be told to look for them.
  useEffect(() => { void client.invalidateQueries({ queryKey: queryKeys.jobs }) }, [scanning, client])

  return dialog ?? null
}

/** Explains above a location's files why they may be out of date. */
export function ConnectionProblemBanner({ status, navigate }: { status?: ConnectionHealthStatusDTO; navigate: Navigate }) {
  const { can } = usePermissions()
  const { run, scanning, dialog } = useHealthActions(navigate)
  if (!status || !hasProblem(status)) return null
  const { title, detail } = problemText(status, can)
  return <div role="status" className="flex flex-wrap items-center gap-3 border-b border-tone-yellow-border bg-tone-yellow-bg px-4 py-2.5 text-[13px]">
    <Icon name="warning" size={16} className="shrink-0 text-tone-yellow-fg" />
    <div className="min-w-0 flex-1"><strong className="font-medium">{title}</strong>
      {detail && <p className="whitespace-pre-line text-muted-foreground">{detail}</p>}</div>
    <div className="flex shrink-0 flex-wrap gap-1.5">{problemActions(status, can).map(action =>
      <Button key={action} size="sm" disabled={action === 'rescan' && scanning} onClick={() => run(action, status)}>
        {healthActionLabels[action]}</Button>)}</div>
    {dialog}
  </div>
}

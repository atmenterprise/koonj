import { connectorLabel } from '../../api/mappers'
import { useState } from 'react'
import { useDeleteConnection, useScanSourcesMutation } from '../../api/hooks/mutations'
import { useConnectionHealth, useConnections } from '../../api/hooks/queries'
import type { StorageConnectionDTO } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Dialog, type Navigate } from '../../shared/ui/feedback'
import { Badge, Button, Icon, count } from '../../shared/ui/primitives'
import { ConnectionActions, ConnectionDetailsRow, ConnectionName } from './ConnectionRow'
import { createColumnHelper, tableFeatures, useTable } from '@tanstack/react-table'
import { DataTable } from '../../components/ui/data-table'
import { ConnectionSettings } from './ConnectionSettings'
import { connectionBadge } from './connectionHealth'
import { roles } from './StorageConnectivity'

const pageSize = 12
const noConnections: StorageConnectionDTO[] = []
const features = tableFeatures({})
const column = createColumnHelper<typeof features, StorageConnectionDTO>()
const roleFilters = [
  { value: 'all', label: 'All roles' },
  { value: 'SOURCE', label: 'Sources' },
  { value: 'TARGET', label: 'Targets' },
] as const
type RoleFilter = typeof roleFilters[number]['value']

function filterConnections(connections: StorageConnectionDTO[], search: string, role: RoleFilter, provider: string) {
  const term = search.trim().toLowerCase()
  return connections.filter(connection => {
    if (role !== 'all' && connection.role !== role && connection.role !== 'BOTH') return false
    if (provider && connectorLabel(connection) !== provider) return false
    return !term || [connection.name, connection.basePathOrBucket, connection.endpointUrl, connection.region,
      connection.connectorId, connectorLabel(connection)].some(value => value?.toLowerCase().includes(term))
  })
}

export function StorageConnectionsPage({ edit, navigate }: { edit: string | null; navigate: Navigate }) {
  const { can } = usePermissions()
  const canManage = can('STORAGE_MANAGE')
  const connections = useConnections()
  const health = useConnectionHealth()
  const states = new Map(health.data?.map(status => [status.connectionId, status.state]))
  const [search, setSearch] = useState('')
  const [role, setRole] = useState<RoleFilter>('all')
  const [provider, setProvider] = useState('')
  const [pageIndex, setPageIndex] = useState(0)
  const [expanded, setExpanded] = useState<string>()
  const [selected, setSettings] = useState<StorageConnectionDTO | 'new'>()
  const [pendingDelete, setPendingDelete] = useState<StorageConnectionDTO>()
  const remove = useDeleteConnection()
  const scanSources = useScanSourcesMutation()

  // A notification can link straight to the settings of a connection.
  const settings = selected ?? connections.data?.find(connection => connection.id === edit)

  function closeSettings() {
    setSettings(undefined)
    if (edit) navigate('/management')
  }

  function goToPage(next: number) {
    setPageIndex(next)
    setExpanded(undefined)
  }

  const registered = connections.data ?? noConnections
  const filtered = filterConnections(registered, search, role, provider)
  const pages = Math.max(1, Math.ceil(filtered.length / pageSize))
  const page = Math.min(pageIndex, pages - 1)
  const start = page * pageSize
  const visible = filtered.slice(start, start + pageSize)
  const columns = column.columns([
    column.display({ id: 'connection', header: 'Connection', meta: { rowHeader: true }, cell: ({ row }) => <ConnectionName connection={row.original} /> }),
    column.accessor('basePathOrBucket', { header: 'Path or bucket', meta: { className: 'connection-row-path' } }),
    column.accessor(connection => roles[connection.role], { id: 'role', header: 'Role' }),
    column.display({ id: 'status', header: 'Status', cell: ({ row }) => {
      const { label, tone } = connectionBadge(row.original.active, states.get(row.original.id))
      return <Badge dot tone={tone}>{label}</Badge>
    } }),
    column.display({ id: 'actions', header: 'Actions', meta: { headerClassName: 'text-right' }, cell: ({ row }) =>
      <ConnectionActions connection={row.original} expanded={expanded === row.original.id}
        onToggle={() => setExpanded(expanded === row.original.id ? undefined : row.original.id)}
        onEdit={canManage ? () => setSettings(row.original) : undefined} /> }),
  ])
  const table = useTable({ features, columns, data: visible, getRowId: connection => connection.id })

  if (connections.error && !(canManage && (settings || pendingDelete))) return <ApiPageState loadingLabel="Loading storage connections" error={connections.error}
    retry={() => void connections.refetch()} retrying={connections.isFetching} />
  if (connections.isPending) return <ApiPageState loadingLabel="Loading storage connections" />

  const active = registered.filter(connection => connection.active).length
  const hasActiveSources = registered.some(connection => connection.active && connection.role !== 'TARGET')

  return <>
    <section className="panel connection-directory" aria-labelledby="connection-directory-title">
      <div className="panel-heading connection-directory-heading">
        <div><h2 id="connection-directory-title">All connections</h2>
          <p>{count(registered.length)} registered · {count(active)} active</p>
        </div>
        {canManage && <div className="row-actions connection-directory-actions">
          <Button variant="primary" icon="server" onClick={() => setSettings('new')}>Add connection</Button>
          <Button icon="scan" aria-label="Scan all active sources" title="Queue scans for all active source connections"
            disabled={!hasActiveSources || scanSources.isPending} onClick={() => scanSources.mutate()}>
            {scanSources.isPending ? 'Queuing scans…' : 'Scan Now'}
          </Button>
        </div>}
      </div>
      {registered.length > 0 && <div className="table-tools connection-directory-tools">
        <div className="filters" role="group" aria-label="Filter by connection role">
          {roleFilters.map(filter => <button type="button" key={filter.value} aria-pressed={role === filter.value}
            onClick={() => { setRole(filter.value); goToPage(0) }}>{filter.label}</button>)}
        </div>
        <div className="connection-directory-filters">
          <label className="connection-search"><Icon name="search" size={16} /><span className="sr-only">Search connections</span>
            <input type="search" value={search} placeholder="Search connections" onChange={event => { setSearch(event.target.value); goToPage(0) }} />
          </label>
          <label><span className="sr-only">Filter by provider</span>
            <select value={provider} onChange={event => { setProvider(event.target.value); goToPage(0) }}>
              <option value="">All providers</option>
              {[...new Set((connections.data ?? []).map(connectorLabel))].sort().map(item =>
                <option key={item} value={item}>{item}</option>)}
            </select>
          </label>
        </div>
      </div>}
      {visible.length > 0 ? <>
        <div className="connection-table-scroll">
          <DataTable table={table} className="connection-table" role="table" aria-label="Registered storage connections"
            rowProps={row => ({ className: 'connection-row', 'data-expanded': expanded === row.original.id || undefined })}
            renderAfterRow={row => <ConnectionDetailsRow connection={row.original} navigate={navigate} expanded={expanded === row.original.id}
              onEdit={canManage ? () => setSettings(row.original) : undefined}
              onDelete={canManage ? () => { remove.reset(); setPendingDelete(row.original) } : undefined} />} />
        </div>
        <div className="catalog-pagination">
          <span aria-live="polite">{count(start + 1)}–{count(start + visible.length)} of {count(filtered.length)} connections</span>
          {pages > 1 && <div className="catalog-page-actions">
            <Button disabled={page === 0} onClick={() => goToPage(page - 1)}>Previous</Button>
            <span>Page {count(page + 1)} of {count(pages)}</span>
            <Button disabled={page + 1 >= pages} onClick={() => goToPage(page + 1)}>Next</Button>
          </div>}
        </div>
      </> : <p className="empty compact" role="status">{registered.length ? 'No connections match these filters.' : 'No storage connections configured.'}</p>}
    </section>
    {canManage && settings && <ConnectionSettings connection={settings === 'new' ? undefined : settings} onClose={closeSettings} />}
    {canManage && pendingDelete && <Dialog title="Delete connection" onClose={() => { if (!remove.isPending) setPendingDelete(undefined) }}>
      <div className="dialog-body">
        <p>Delete {pendingDelete.name}?</p>
      </div>
      <div className="dialog-footer">
        <Button disabled={remove.isPending} onClick={() => setPendingDelete(undefined)}>Cancel</Button>
        <Button disabled={remove.isPending} variant="danger" onClick={() => remove.mutate(pendingDelete.id, {
          onSuccess: () => setPendingDelete(undefined),
        })}>{remove.isPending ? 'Deleting…' : 'Delete connection'}</Button>
      </div>
    </Dialog>}
  </>
}

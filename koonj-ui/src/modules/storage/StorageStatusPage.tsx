import { useState } from 'react'
import { ConnectorIcon, hasBrandMark } from '../../shared/ui/ConnectorIcon'
import { useQueries } from '@tanstack/react-query'
import { createColumnHelper, tableFeatures, useTable } from '@tanstack/react-table'
import { DataTable } from '../../components/ui/data-table'
import { Select, SelectContent, SelectItem, SelectSeparator, SelectTrigger, SelectValue } from '../../components/ui/select'
import type { StorageLocationStatusDTO } from '../../api/types'
import { connectionStatusOptions, useStorageLocations, useStorageUsage, useTransferJobs } from '../../api/hooks/queries'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { isActiveJob, isObjectStorage, connectorLabel } from '../../api/mappers'
import { cn } from '../../lib/utils'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Card, CopyField, EmptyState, PageHeader, StatStrip, toneSoft } from '../../shared/ui/layout'
import { Badge, Button, Icon, bytes, count, percent, storageName } from '../../shared/ui/primitives'
import { ConnectionStatus, currentCapacity, roles, type ConnectionProbe } from './StorageConnectivity'
import { currency, monthlySavings, savingsRate, summarizeUsage, type LocationUsage } from './storageUsage'

const noLocations: StorageLocationStatusDTO[] = []
const features = tableFeatures({})
const column = createColumnHelper<typeof features, StorageLocationStatusDTO>()
const all = 'all'

/** Thin horizontal meter; `tone` colours the filled part. */
function Bar({ value, label, tone = 'bg-track' }: { value: number; label: string; tone?: string }) {
  return <div role="meter" aria-label={label} aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(value)}
    className="h-1.5 w-full overflow-hidden rounded-full bg-subtle">
    <span className={cn('block h-full rounded-full', tone)} style={{ width: `${Math.min(100, value)}%` }} />
  </div>
}

function LocationIcon({ connection }: { connection: StorageLocationStatusDTO }) {
  const cloud = isObjectStorage(connection)
  return <span className={cn('grid size-8 shrink-0 place-items-center rounded-lg ring-1',
    toneSoft[cloud && !hasBrandMark(connection.connectorId, connection.preset) ? 'blue' : 'neutral'])}>
    <ConnectorIcon connectorId={connection.connectorId} preset={connection.preset} kind={cloud ? 'OBJECT' : 'MOUNTED'} /></span>
}

function Savings({ reclaimedBytes, description }: { reclaimedBytes: number; description: string }) {
  const monthly = monthlySavings(reclaimedBytes)
  return <Card title="Estimated savings" description={description}
    footer={<span>Illustrative: {currency.format(savingsRate)} net saving per GB of reclaimed local space per month.</span>}>
    <div className="flex flex-wrap items-end gap-x-8 gap-y-3">
      <div className="grid"><span className="text-3xl font-semibold tracking-tight tabular-nums text-positive">{currency.format(monthly)}</span>
        <span className="text-xs text-muted-foreground">per month</span></div>
      <div className="grid"><span className="text-xl font-semibold tracking-tight tabular-nums">{currency.format(monthly * 12)}</span>
        <span className="text-xs text-muted-foreground">per year</span></div>
      <div className="grid"><span className="text-xl font-semibold tracking-tight tabular-nums">{bytes(reclaimedBytes)}</span>
        <span className="text-xs text-muted-foreground">reclaimed</span></div>
    </div>
  </Card>
}

function TransferActivity({ locationId }: { locationId?: string }) {
  const jobs = useTransferJobs()
  const transfers = jobs.data?.filter(job => job.operation !== 'SCAN' && isActiveJob(job)
    && (!locationId || job.sourceConnectionId === locationId || job.targetConnectionId === locationId))
  const throughput = transfers?.reduce((sum, job) => sum + job.transferredBytes / Math.max(1,
    (Date.now() - Date.parse(job.startedAt ?? job.createdAt)) / 1000), 0)
  return <Card title="Transfer activity" description={locationId ? 'Archives and recalls involving this location.' : 'Archives and recalls across all locations.'}>
    {transfers ? <div className="flex flex-wrap items-end gap-x-8 gap-y-3">
      <div className="grid"><span className="text-3xl font-semibold tracking-tight tabular-nums">{count(transfers.length)}</span>
        <span className="text-xs text-muted-foreground">active transfers</span></div>
      <div className="grid"><span className="text-xl font-semibold tracking-tight tabular-nums">{bytes(throughput ?? 0)}/s</span>
        <span className="text-xs text-muted-foreground">average transfer rate</span></div>
    </div> : <p className="text-[13px] text-muted-foreground">{jobs.isError ? 'Transfer activity is unavailable.' : 'Loading transfer activity…'}</p>}
  </Card>
}

function PortfolioOverview({ summary, canViewActivity }: { summary: ReturnType<typeof summarizeUsage>; canViewActivity: boolean }) {
  const total = summary.mounted.sizeBytes + summary.object.sizeBytes
  const tiers = [
    { name: 'Local and NAS', data: summary.mounted, color: 'bg-track', unit: 'files' },
    { name: 'Object storage', data: summary.object, color: 'bg-tone-blue-fg/70', unit: 'objects' },
  ]
  return <>
    <StatStrip className="mb-0" label="Storage summary" items={[
      { id: 'total', label: 'Cataloged footprint', value: bytes(total), icon: 'layers', hint: `${count(summary.locations.size)} locations, every stored copy` },
      { id: 'mounted', label: 'Local and NAS', value: bytes(summary.mounted.sizeBytes), icon: 'drive', hint: `${count(summary.mounted.fileCount)} files` },
      { id: 'object', label: 'Object storage', value: bytes(summary.object.sizeBytes), icon: 'cloud', tone: 'blue', hint: `${count(summary.object.fileCount)} objects` },
      { id: 'reclaimed', label: 'Local space reclaimed', value: bytes(summary.reclaimed.sizeBytes), icon: 'check', tone: 'green', hint: `${count(summary.reclaimed.fileCount)} archived references` },
    ]} />
    <div className="grid gap-6 lg:grid-cols-2">
      <Card title="Footprint by tier" description="Where cataloged bytes are stored.">
        <div className="flex h-3 gap-0.5 overflow-hidden rounded-full bg-subtle" aria-hidden="true">
          {total > 0 && tiers.filter(tier => tier.data.sizeBytes > 0).map(tier =>
            <span key={tier.name} className={tier.color} style={{ width: `${percent(tier.data.sizeBytes, total)}%` }} />)}
        </div>
        <ul className="mt-4 grid gap-2">{tiers.map(tier => <li key={tier.name} className="flex items-center gap-2.5 text-[13px]">
          <i className={cn('size-2.5 rounded-sm', tier.color)} />
          <span className="flex-1">{tier.name}<span className="ml-2 text-xs text-muted-foreground">{count(tier.data.fileCount)} {tier.unit}</span></span>
          <span className="text-muted-foreground tabular-nums">{percent(tier.data.sizeBytes, total).toFixed(1)}%</span>
          <strong className="w-20 text-right font-medium tabular-nums">{bytes(tier.data.sizeBytes)}</strong>
        </li>)}</ul>
      </Card>
      <Savings reclaimedBytes={summary.reclaimed.sizeBytes} description="Across all locations." />
    </div>
    {canViewActivity && <TransferActivity />}
  </>
}

function LocationOverview({ location, probe, onBack, canViewActivity }: {
  location: LocationUsage; probe?: ConnectionProbe; onBack: () => void; canViewActivity: boolean
}) {
  const { connection, stored, reclaimed, classes } = location
  const cloud = isObjectStorage(connection)
  const capacity = currentCapacity(connection, probe)
  const classTotal = [...classes.values()].reduce((sum, item) => sum + item.sizeBytes, 0)
  return <>
    <Card>
      <div className="flex flex-wrap items-start gap-4">
        <LocationIcon connection={connection} />
        <div className="grid min-w-0 flex-1 gap-0.5">
          <h2 className="text-[15px] font-semibold tracking-tight">{connection.name}</h2>
          <p className="text-[13px] text-muted-foreground">{connectorLabel(connection)} · {roles[connection.role]}</p>
        </div>
        <ConnectionStatus connection={connection} probe={probe} detailed />
        <Button size="sm" variant="quiet" icon="parent" onClick={onBack}>All locations</Button>
      </div>
      <dl className="mt-4 grid gap-4 sm:grid-cols-3">
        <div className="grid min-w-0 gap-1.5"><dt className="text-xs font-medium text-muted-foreground">{cloud ? 'Bucket' : 'Path'}</dt>
          <dd><CopyField value={connection.basePathOrBucket} label={cloud ? 'bucket' : 'path'} /></dd></div>
        {connection.region && <div className="grid gap-1.5"><dt className="text-xs font-medium text-muted-foreground">Region</dt>
          <dd className="flex h-9 items-center text-[13px]">{connection.region}</dd></div>}
        {connection.endpointUrl && <div className="grid min-w-0 gap-1.5"><dt className="text-xs font-medium text-muted-foreground">Endpoint</dt>
          <dd><CopyField value={connection.endpointUrl} label="endpoint" /></dd></div>}
      </dl>
    </Card>
    <StatStrip className="mb-0" label="Location summary" items={[
      { id: 'usage', label: 'Cataloged usage', value: bytes(stored.sizeBytes), icon: cloud ? 'cloud' : 'drive', hint: `${count(stored.fileCount)} ${cloud ? 'objects' : 'files'}` },
      { id: 'reclaimed', label: cloud ? 'Reclaimed by archives here' : 'Local space reclaimed', value: bytes(reclaimed.sizeBytes), icon: 'check', tone: 'green',
        hint: `${count(reclaimed.fileCount)} archived references` },
      ...(capacity ? [{ id: 'free', label: 'Available', value: bytes(capacity.availableBytes), icon: 'server' as const, hint: `of ${bytes(capacity.totalBytes)}` }] : []),
    ]} />
    <div className="grid gap-6 lg:grid-cols-2">
      {cloud ? <Card title="Storage classes" description="Cataloged usage by object storage class."
        footer={<span>Capacity and free space aren’t reported for object storage.</span>}>
        {classes.size ? <ul className="grid gap-3">{[...classes.entries()].sort(([left], [right]) => left.localeCompare(right)).map(([name, data]) =>
          <li key={name} className="grid gap-1.5">
            <div className="flex items-center gap-2 text-[13px]"><strong className="flex-1 font-medium">{storageName[name] ?? name}</strong>
              <span className="text-xs text-muted-foreground">{count(data.fileCount)} objects</span>
              <span className="w-20 text-right tabular-nums">{bytes(data.sizeBytes)}</span></div>
            <Bar value={percent(data.sizeBytes, classTotal)} label={`${storageName[name] ?? name} share`} tone="bg-tone-blue-fg/70" />
          </li>)}</ul> : <EmptyState icon="cloud" title="No cataloged objects" className="py-4" />}
      </Card> : <Card title="Filesystem capacity" description="Reported by the filesystem hosting this path.">
        {capacity ? <div className="grid gap-3">
          <div className="flex items-baseline justify-between gap-2">
            <span className="text-3xl font-semibold tracking-tight tabular-nums">{Math.round(percent(capacity.usedBytes, capacity.totalBytes))}%</span>
            <span className="text-xs text-muted-foreground">used of {bytes(capacity.totalBytes)}</span>
          </div>
          <Bar value={percent(capacity.usedBytes, capacity.totalBytes)} label="Filesystem space used"
            tone={percent(capacity.usedBytes, capacity.totalBytes) > 90 ? 'bg-tone-red-fg' : percent(capacity.usedBytes, capacity.totalBytes) > 75 ? 'bg-tone-yellow-fg' : 'bg-track'} />
          <dl className="flex flex-wrap gap-x-6 gap-y-1 text-xs text-muted-foreground">
            <div className="flex gap-1.5"><dt>Used</dt><dd className="font-medium text-foreground">{bytes(capacity.usedBytes)}</dd></div>
            <div className="flex gap-1.5"><dt>Available to Koonj</dt><dd className="font-medium text-foreground">{bytes(capacity.availableBytes)}</dd></div>
          </dl>
        </div> : <p className="text-[13px] text-muted-foreground">{connection.active && probe?.isFetching ? 'Checking capacity…' : 'Filesystem capacity is unavailable.'}</p>}
      </Card>}
      <Savings reclaimedBytes={reclaimed.sizeBytes} description={cloud ? 'Attributed to archives stored at this location.' : 'From space reclaimed at this location.'} />
    </div>
    {canViewActivity && <TransferActivity locationId={connection.id} />}
  </>
}

export default function StorageStatusPage() {
  const { can } = usePermissions()
  const canViewActivity = can('ACTIVITY_VIEW')
  const connections = useStorageLocations()
  const usage = useStorageUsage()
  const [locationId, setLocationId] = useState(all)
  const locations = connections.data ?? noLocations
  const probes = useQueries({ queries: locations.map(connection => connectionStatusOptions(connection.id, connection.active)) })
  const probeById = new Map(locations.map((connection, index) => [connection.id, probes[index]]))
  const summary = usage.data ? summarizeUsage(locations, usage.data) : undefined
  const selected = summary?.locations.get(locationId)
  const failure = connections.error ?? usage.error
  const largest = Math.max(1, ...[...(summary?.locations.values() ?? [])].map(item => item.stored.sizeBytes))
  const online = locations.filter(connection => probeById.get(connection.id)?.data?.healthy).length

  const columns = column.columns([
    column.display({ id: 'location', header: 'Location', meta: { rowHeader: true }, cell: ({ row: { original: connection } }) =>
      <button type="button" className="group flex min-w-0 items-center gap-3 text-left" onClick={() => setLocationId(connection.id)}>
        <LocationIcon connection={connection} />
        <span className="grid min-w-0"><span className="truncate font-medium group-hover:underline group-hover:underline-offset-4">{connection.name}</span>
          <span className="truncate text-xs font-normal text-muted-foreground">{connectorLabel(connection)}</span></span>
      </button> }),
    column.display({ id: 'role', header: 'Role', cell: ({ row: { original: connection } }) => <Badge>{roles[connection.role]}</Badge> }),
    column.display({ id: 'connectivity', header: 'Connectivity', cell: ({ row: { original: connection } }) =>
      <ConnectionStatus connection={connection} probe={probeById.get(connection.id)} /> }),
    column.display({ id: 'usage', header: 'Cataloged usage', cell: ({ row: { original: connection } }) => {
      const stored = summary?.locations.get(connection.id)?.stored
      return stored ? <div className="grid min-w-[140px] gap-1.5">
        <div className="flex items-baseline justify-between gap-2"><span className="tabular-nums">{bytes(stored.sizeBytes)}</span>
          <span className="text-xs text-muted-foreground">{count(stored.fileCount)} {isObjectStorage(connection) ? 'objects' : 'files'}</span></div>
        <Bar value={percent(stored.sizeBytes, largest)} label={`${connection.name} share of the largest location`} />
      </div> : <span className="text-muted-foreground">—</span>
    } }),
    column.display({ id: 'capacity', header: 'Capacity', cell: ({ row: { original: connection } }) => {
      const probe = probeById.get(connection.id)
      const capacity = currentCapacity(connection, probe)
      if (!capacity) return <span className="text-muted-foreground">{connection.active && probe?.isFetching ? 'Checking…'
        : isObjectStorage(connection) ? 'Not reported' : 'Unavailable'}</span>
      const used = percent(capacity.usedBytes, capacity.totalBytes)
      return <div className="grid min-w-[140px] gap-1.5">
        <div className="flex items-baseline justify-between gap-2"><span className="tabular-nums">{bytes(capacity.availableBytes)} free</span>
          <span className="text-xs text-muted-foreground">of {bytes(capacity.totalBytes)}</span></div>
        <Bar value={used} label={`${connection.name} space used`} tone={used > 90 ? 'bg-tone-red-fg' : used > 75 ? 'bg-tone-yellow-fg' : 'bg-track'} />
      </div>
    } }),
  ])
  const locationTable = useTable({ features, columns, data: locations, getRowId: connection => connection.id })

  return <>
    <PageHeader title="Storage status" description="Compare capacity, cataloged usage and estimated savings across storage locations."
      actions={locations.length > 0 && <Select value={selected ? locationId : all} onValueChange={setLocationId}>
        <SelectTrigger aria-label="Storage location" className="h-9 w-[240px]">
          <span className="flex min-w-0 items-center gap-2"><Icon name="drive" size={14} className="text-muted-foreground" /><SelectValue /></span>
        </SelectTrigger>
        <SelectContent align="end">
          <SelectItem value={all}>All locations</SelectItem>
          <SelectSeparator />
          {locations.map(connection => <SelectItem key={connection.id} value={connection.id}>{connection.name}</SelectItem>)}
        </SelectContent>
      </Select>} />
    {failure ? <ApiPageState loadingLabel="Loading storage usage" error={failure}
      retrying={connections.isFetching || usage.isFetching}
      retry={() => { if (connections.isError) void connections.refetch(); if (usage.isError) void usage.refetch() }} />
      : connections.isPending || !summary ? <ApiPageState loadingLabel="Loading storage usage" />
        : !locations.length ? <Card><EmptyState icon="drive" title="No storage locations yet">
          Add a storage connection in Management to see capacity and usage here.</EmptyState></Card>
        : <div className="grid gap-6">
          {selected ? <LocationOverview location={selected} probe={probeById.get(selected.connection.id)} onBack={() => setLocationId(all)}
            canViewActivity={canViewActivity} />
            : <PortfolioOverview summary={summary} canViewActivity={canViewActivity} />}
          {!selected && <Card title="Locations" flush
            description={`${count(locations.length)} registered · ${count(online)} online. Active connections are checked when this page opens.`}>
            <div className="overflow-x-auto">
              <DataTable table={locationTable} className="min-w-[760px]" aria-label="Storage locations" />
            </div>
          </Card>}
        </div>}
  </>
}

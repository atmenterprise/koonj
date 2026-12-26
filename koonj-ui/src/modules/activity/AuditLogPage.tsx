import { useState } from 'react'
import { createColumnHelper, tableFeatures, useTable } from '@tanstack/react-table'
import { DataTable } from '../../components/ui/data-table'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { jobHistoryKey, queryKeys, useCatalogLocations, useTransferJobs } from '../../api/hooks/queries'
import { isActiveJob, jobLabels, operationLabels, queuedLabel } from '../../api/mappers'
import type { JobAction, TransferJobDTO } from '../../api/types'
import { transferService } from '../../api/services/transferService'
import { useAuth } from '../../auth/AuthProvider'
import { usePermissions } from '../../auth/WorkspacePermissions'
import {
  DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger,
} from '../../components/ui/dropdown-menu'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '../../components/ui/select'
import { Tooltip } from '../../components/ui/tooltip'
import { cn } from '../../lib/utils'
import { useActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { errorDetail } from '../../shared/notifications/activity'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { JobStatusBadge, type Navigate } from '../../shared/ui/feedback'
import { Avatar, EmptyState, PageHeader, StatStrip, StatusDot, toneSoft } from '../../shared/ui/layout'
import { Button, Icon, count, date, duration, percent, relativeTime, time } from '../../shared/ui/primitives'
import { JobDetails } from './JobDetails'

const pageSize = 25
const features = tableFeatures({})
const column = createColumnHelper<typeof features, TransferJobDTO>()
const filters = { all: 'All activity', active: 'In progress', completed: 'Completed', attention: 'Needs attention' } as const
type Filter = keyof typeof filters
const operations = { all: 'All operations', ARCHIVE: 'Archive', RECALL: 'Recall', SCAN: 'Scan' } as const
type OperationFilter = keyof typeof operations
const operationStyle = {
  ARCHIVE: { icon: 'upload', tone: 'yellow' },
  RECALL: { icon: 'download', tone: 'blue' },
  SCAN: { icon: 'scan', tone: 'neutral' },
} as const
const needsAttention = (job: TransferJobDTO) => job.status === 'FAILED' || job.status === 'PARTIAL_FAILURE'
const inProgress = (job: TransferJobDTO) => isActiveJob(job) || job.status === 'PAUSED'
const matchesFilter: Record<Filter, (job: TransferJobDTO) => boolean> = {
  all: () => true, active: inProgress, completed: job => job.status === 'COMPLETED', attention: needsAttention,
}
const controls = {
  PAUSE: { label: 'Pause', icon: 'pause' },
  RESUME: { label: 'Resume', icon: 'play' },
  STOP: { label: 'Stop', icon: 'stop' },
  RESTART: { label: 'Restart', icon: 'retry' },
} as const

function actionsFor(job: TransferJobDTO, can: ReturnType<typeof usePermissions>['can']): JobAction[] {
  if (!job.controllable || !can('ACTIVITY_CONTROL')) return []
  const canRun = job.operation === 'SCAN' ? can('CATALOG_OPERATE') || can('STORAGE_MANAGE')
    : can('TRANSFER_RUN') && (job.operation !== 'ARCHIVE' || job.archiveMode !== 'PURGE' || can('TRANSFER_PURGE'))
  if (job.status === 'RUNNING' || job.status === 'PENDING') return ['PAUSE', 'STOP']
  if (job.status === 'PAUSING') return ['STOP']
  if (job.status === 'PAUSED') return canRun ? ['RESUME', 'STOP'] : ['STOP']
  if (job.status === 'STOPPED' && !job.restartedAs && canRun) return ['RESTART']
  return []
}

function JobProgress({ job }: { job: TransferJobDTO }) {
  const running = ['RUNNING', 'PAUSING', 'STOPPING'].includes(job.status)
  const indeterminate = running && !job.totalFiles
  const value = job.status === 'COMPLETED' ? 100 : percent(job.processedFiles, job.totalFiles)
  const unit = job.operation === 'SCAN' ? (job.totalFiles === 1 ? 'entry' : 'entries') : (job.totalFiles === 1 ? 'file' : 'files')
  return <div className="activity-progress" data-status={job.status}>
    <div className="activity-progress-caption">
      {running && <span className="activity-progress-spinner"><Icon name="retry" size={12} /></span>}
      <span>{job.status === 'PENDING' ? queuedLabel(job) : indeterminate ? 'Preparing…' : `${count(job.processedFiles)} / ${count(job.totalFiles)} ${unit}`}</span>
      {job.failedFiles > 0 && <span className="ml-auto font-medium text-error">{count(job.failedFiles)} failed</span>}
    </div>
    <div className={`activity-progress-meter${indeterminate ? ' indeterminate' : ''}`}
      role="progressbar" aria-label={`Progress of job ${job.id}`} aria-valuenow={indeterminate ? undefined : value}
      aria-valuetext={indeterminate ? 'Preparing' : undefined}>
      <span style={indeterminate ? undefined : { width: `${value}%` }} />
    </div>
  </div>
}

/** Absolute time in a tooltip, relative time on screen. */
function When({ timestamp, fallback }: { timestamp?: string | null; fallback: string }) {
  if (!timestamp) return <span className="text-muted-foreground">{fallback}</span>
  return <Tooltip content={`${date(timestamp)} · ${time(timestamp)}`} side="top">
    <time dateTime={timestamp} className="whitespace-nowrap">{relativeTime(timestamp)}</time>
  </Tooltip>
}

function elapsed(job: TransferJobDTO) {
  if (!job.startedAt) return undefined
  const end = job.completedAt ? Date.parse(job.completedAt) : isActiveJob(job) ? Date.now() : undefined
  return end === undefined ? undefined : duration(Math.max(0, Math.round((end - Date.parse(job.startedAt)) / 1000)))
}

export default function AuditLogPage({ initialJob, navigate }: { initialJob: string | null; navigate: Navigate }) {
  const { user } = useAuth()
  const { can } = usePermissions()
  const canBrowse = can('CATALOG_VIEW')
  const { notify } = useActivityNotifications()
  const client = useQueryClient()
  const jobs = useTransferJobs(true, true)
  const connections = useCatalogLocations(canBrowse)
  const [filter, setFilter] = useState<Filter>('all')
  const [operation, setOperation] = useState<OperationFilter>('all')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState<number>()
  const [expanded, setExpanded] = useState(initialJob)
  const control = useMutation({
    mutationFn: ({ id, action }: { id: string; action: JobAction }) => transferService.controlJob(id, action),
    onSuccess: (updated, { id, action }) => {
      client.setQueryData<TransferJobDTO[]>(jobHistoryKey, previous => action === 'RESTART'
        ? [updated, ...(previous ?? []).filter(job => job.id !== updated.id)
          .map(job => job.id === id ? { ...job, restartedAs: updated.id } : job)]
        : (previous ?? []).map(job => job.id === id ? updated : job))
      if (action === 'RESTART') {
        setFilter('all')
        setOperation('all')
        setSearch('')
        setPage(0)
        setExpanded(updated.id)
      }
      void client.invalidateQueries({ queryKey: queryKeys.jobs })
      void client.invalidateQueries({ queryKey: queryKeys.activeArchives })
      if (updated.status === 'PAUSED' || updated.status === 'STOPPED') void client.invalidateQueries({ queryKey: queryKeys.files })
    },
    onError: (error, { action }) => {
      notify({ tone: 'error', title: `Could not ${controls[action].label.toLowerCase()} job`, detail: errorDetail(error) })
      void client.invalidateQueries({ queryKey: queryKeys.jobs })
    },
  })
  const nameOf = (id: string | null) => {
    if (!id) return '—'
    if (!canBrowse) return id
    return connections.data?.find(item => item.id === id)?.name
      ?? (connections.isPending ? 'Loading connection…' : 'Unknown connection')
  }
  const actorOf = (job: TransferJobDTO) => {
    if (job.triggeredByName) return job.triggeredByName
    const account = job.triggeredBy
    if (user && account && (account === user.id || account.toLowerCase() === user.email?.toLowerCase())) return user.name
    return account ?? 'Not recorded'
  }
  async function copyId(id: string) {
    try {
      await navigator.clipboard.writeText(id)
      notify({ tone: 'success', title: 'Job ID copied', detail: id })
    } catch {
      notify({ tone: 'error', title: 'Clipboard unavailable', detail: id })
    }
  }

  const all = jobs.data ?? []
  const byOperation = all.filter(job => operation === 'all' || job.operation === operation)
  const query = search.trim().toLowerCase()
  const filtered = byOperation.filter(job => matchesFilter[filter](job)
    && [job.id, operationLabels[job.operation], jobLabels[job.status], nameOf(job.sourceConnectionId),
      nameOf(job.targetConnectionId), actorOf(job), job.triggeredBy ?? '', ...job.requestedPaths].join(' ').toLowerCase().includes(query))
  const pageCount = Math.max(1, Math.ceil(filtered.length / pageSize))
  const selectedPage = Math.min(pageCount - 1, page ?? Math.max(0, Math.floor(filtered.findIndex(job => job.id === initialJob) / pageSize)))
  const visible = filtered.slice(selectedPage * pageSize, (selectedPage + 1) * pageSize)
  const running = all.filter(isActiveJob).length
  const filtering = filter !== 'all' || operation !== 'all' || !!query

  const columns = column.columns([
    column.display({ id: 'activity', header: 'Activity', cell: ({ row: { original: job } }) => {
      const open = expanded === job.id
      const style = operationStyle[job.operation]
      const firstPath = job.requestedPaths[0]
      return <div className="flex min-w-0 items-center gap-2">
        <Button className="activity-disclosure" size="icon" variant="quiet" icon={open ? 'down' : 'chevron'}
          aria-label={`Details for ${operationLabels[job.operation].toLowerCase()} job ${job.id}`}
          aria-expanded={open} aria-controls={open ? 'job-details-' + job.id : undefined} onClick={() => setExpanded(open ? null : job.id)} />
        <span className={cn('grid size-8 shrink-0 place-items-center rounded-lg ring-1', toneSoft[style.tone])}><Icon name={style.icon} size={15} /></span>
        <span className="grid min-w-0 gap-0.5">
          <span className="flex items-center gap-2"><strong className="font-medium">{operationLabels[job.operation]}</strong>
            <code title={job.id} className="rounded bg-subtle px-1 text-[11px] text-muted-foreground">{job.id.slice(0, 8)}</code></span>
          {firstPath && <span className="max-w-[26ch] truncate text-xs text-muted-foreground" title={job.requestedPaths.join('\n')}>
            {firstPath}{job.requestedPaths.length > 1 && ` +${job.requestedPaths.length - 1}`}</span>}
        </span>
      </div>
    } }),
    column.display({ id: 'route', header: 'Route', cell: ({ row: { original: job } }) => {
      const destination = job.targetConnectionId ? nameOf(job.targetConnectionId) : undefined
      return <div className="flex min-w-0 flex-wrap items-center gap-1.5 text-[13px]">
        <span className="truncate">{nameOf(job.sourceConnectionId)}</span>
        {destination && <><Icon name="arrow" size={13} className="text-muted-foreground" /><span className="sr-only"> to </span>
          <span className="truncate">{destination}</span></>}
      </div>
    } }),
    column.display({ id: 'status', header: 'Status', cell: ({ row: { original: job } }) => <div className="grid gap-2">
      <JobStatusBadge status={job.status} />
      {job.status !== 'COMPLETED' && <JobProgress job={job} />}
    </div> }),
    column.display({ id: 'actor', header: 'Triggered by', cell: ({ row: { original: job } }) => {
      const actor = actorOf(job)
      return <span className="flex min-w-0 items-center gap-2"><Avatar name={actor} size={22} /><span className="truncate" title={actor}>{actor}</span></span>
    } }),
    column.display({ id: 'started', header: 'Started', cell: ({ row: { original: job } }) => <div className="grid gap-0.5">
      <When timestamp={job.startedAt} fallback={job.status === 'PENDING' ? 'Queued' : 'Not recorded'} />
      {elapsed(job) && <small className="flex items-center gap-1 text-xs text-muted-foreground"><Icon name="clock" size={11} />{elapsed(job)}</small>}
    </div> }),
    column.display({ id: 'actions', header: 'Actions', meta: { srOnlyHeader: true, className: 'text-right' }, cell: ({ row: { original: job } }) => {
      const actions = actionsFor(job, can)
      return <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button size="icon" variant="quiet" icon="more" aria-label={`Actions for ${operationLabels[job.operation].toLowerCase()} job ${job.id}`} />
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" className="w-52">
          {actions.length > 0 && <>
            <DropdownMenuLabel>Job control</DropdownMenuLabel>
            {actions.map(action => <DropdownMenuItem key={action} disabled={control.isPending}
              onSelect={() => control.mutate({ id: job.id, action })}>
              <Icon name={controls[action].icon} size={14} />
              <span className="grid"><span>{controls[action].label}</span>
                {(action === 'PAUSE' || action === 'STOP') && <small className="text-[11px] text-muted-foreground">At the next safe checkpoint</small>}</span>
            </DropdownMenuItem>)}
            <DropdownMenuSeparator />
          </>}
          <DropdownMenuItem onSelect={() => setExpanded(expanded === job.id ? null : job.id)}>
            <Icon name="details" size={14} />{expanded === job.id ? 'Hide details' : 'Show details'}</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => void copyId(job.id)}><Icon name="copy" size={14} />Copy job ID</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
    } }),
  ])
  const table = useTable({ features, columns, data: visible, getRowId: job => job.id })

  if (jobs.isError && !jobs.data) return <ApiPageState loadingLabel="Loading activity" error={jobs.error}
    retry={() => void jobs.refetch()} retrying={jobs.isFetching} />
  if (jobs.isPending) return <ApiPageState loadingLabel="Loading activity" />

  return <>
    <PageHeader title="Activity log" description="Track the archive, recall and scan jobs started in this project."
      eyebrow={<><StatusDot tone={running ? 'blue' : 'green'} pulse={running > 0} />
        {running ? `${count(running)} ${running === 1 ? 'job' : 'jobs'} running · updating live` : 'Live · all jobs idle'}</>} />
    <StatStrip label="Activity filters" selected={filter} onSelect={id => { setFilter(id as Filter); setPage(0) }} items={[
      { id: 'all', label: filters.all, value: count(byOperation.length), icon: 'activity' },
      { id: 'active', label: filters.active, value: count(byOperation.filter(inProgress).length), icon: 'retry', tone: 'blue' },
      { id: 'completed', label: filters.completed, value: count(byOperation.filter(matchesFilter.completed).length), icon: 'check', tone: 'green' },
      { id: 'attention', label: filters.attention, value: count(byOperation.filter(needsAttention).length), icon: 'warning', tone: 'red' },
    ]} />
    <section className="panel activity-panel" aria-label="Job history">
      <div className="flex flex-wrap items-center gap-2 border-b border-border px-4 py-3">
        <label className="catalog-filter">
          <Icon name="search" size={14} className="text-muted-foreground" />
          <span className="sr-only">Search activity</span>
          <input type="search" placeholder="Search by job, path, location or person" value={search}
            onChange={event => { setSearch(event.target.value); setPage(0) }}
            onKeyDown={event => { if (event.key === 'Escape' && search) { event.preventDefault(); setSearch('') } }} />
        </label>
        <Select value={operation} onValueChange={value => { setOperation(value as OperationFilter); setPage(0) }}>
          <SelectTrigger aria-label="Filter by operation" className="w-[160px]">
            <span className="flex min-w-0 items-center gap-1.5"><Icon name="filter" size={13} className="text-muted-foreground" /><SelectValue /></span>
          </SelectTrigger>
          <SelectContent>{Object.entries(operations).map(([id, label]) => <SelectItem key={id} value={id}>{label}</SelectItem>)}</SelectContent>
        </Select>
        {filtering && <Button size="sm" variant="quiet" icon="close" onClick={() => { setFilter('all'); setOperation('all'); setSearch(''); setPage(0) }}>Clear</Button>}
        <span className="ml-auto text-xs text-muted-foreground tabular-nums" aria-live="polite">
          {count(filtered.length)} {filtered.length === 1 ? 'job' : 'jobs'}</span>
      </div>
      {visible.length > 0 ?
        <div className="activity-viewport" role="region" aria-label="Scrollable activity table" tabIndex={0}>
          <DataTable table={table} className="activity-table activity-ledger"
            colgroup={<colgroup><col className="w-[30%]" /><col className="w-[22%]" /><col className="w-[190px]" />
              <col className="w-[170px]" /><col className="w-[120px]" /><col className="w-[52px]" /></colgroup>}
            rowProps={row => ({ className: expanded === row.original.id ? 'expanded' : undefined })}
            renderAfterRow={row => expanded === row.original.id && <tr className="details-row">
              <td colSpan={6} className="details-cell"><JobDetails job={row.original} id={'job-details-' + row.original.id} actor={actorOf(row.original)} navigate={navigate} /></td>
            </tr>} />
        </div>
        : <EmptyState icon={filtering ? 'search' : 'activity'} title={filtering ? 'No matching jobs' : 'No activity yet'}
          action={filtering && <Button size="sm" onClick={() => { setFilter('all'); setOperation('all'); setSearch('') }}>Clear filters</Button>}>
          {filtering ? 'Try a different search or filter.' : 'Jobs appear here when you scan, archive or recall from the Catalog.'}
        </EmptyState>}
      {pageCount > 1 && <div className="catalog-pagination">
        <span>Page {selectedPage + 1} of {pageCount}</span>
        <div className="catalog-page-actions">
          <Button size="sm" disabled={selectedPage === 0} onClick={() => setPage(selectedPage - 1)}>Previous</Button>
          <Button size="sm" disabled={selectedPage + 1 === pageCount} onClick={() => setPage(selectedPage + 1)}>Next</Button>
        </div>
      </div>}
    </section>
  </>
}
